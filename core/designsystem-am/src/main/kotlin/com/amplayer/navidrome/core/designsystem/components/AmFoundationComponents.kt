package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.physics.drawLiquidInteractiveHighlight
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.glow.mochiPressGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.shape.MochiRoundedRectangle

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
    val deformModifier = if (onClick != null) {
        Modifier.weiloCardPressFeedback(
            shape = shape,
            scale = 0.98f,
            enableGlow = false,
        )
    } else {
        Modifier
    }
    val glowModifier = if (onClick != null && !reduceMotion) {
        Modifier.mochiPressGlow(state = rememberMochiGlowState(), shape = shape)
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
            .clip(shape)
            .background(containerColor, shape)
            .then(glowModifier)
            .border(0.5.dp, borderColor, shape)
            .then(clickableModifier),
        content = content,
    )
}

/**
 * Solid Apple Music brand-red pill button (`AmShapes.Pill`).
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
        containerColor = if (enabled) containerColor else containerColor.copy(alpha = 0.45f),
        contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.65f),
        enabled = enabled,
        height = height,
    )
}

/**
 * Tinted 12% (Light) / 16% (Dark/OLED) brand-red pill button used for Play / Shuffle CTAs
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
        containerColor = if (enabled) containerColor else containerColor.copy(alpha = 0.5f),
        contentColor = if (enabled) accentColor else accentColor.copy(alpha = 0.45f),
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
    containerColor: Color,
    contentColor: Color,
    enabled: Boolean,
    height: Dp,
) {
    val state = rememberLiquidButtonState()
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val highlightTuning = LocalLiquidGlassTuning.current.pressHighlight

    Box(
        modifier = modifier
            .height(height)
            .liquidButtonGesture(
                state = state,
                enabled = enabled,
                allowVerticalScrollYield = true,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Directional Liquid Glass silhouette & zero-lag fingertip specular highlight
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val def = state.currentDeformation(size, density, reducedMotion)
                    translationX = def.translationX
                    translationY = def.translationY
                    scaleX = def.scaleX
                    scaleY = def.scaleY
                    transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                }
                .clip(AmShapes.Pill)
                .background(containerColor, AmShapes.Pill)
                .drawWithContent {
                    drawContent()
                    val def = state.currentDeformation(size, density, reducedMotion)
                    drawLiquidInteractiveHighlight(
                        deformation = def,
                        shape = AmShapes.Pill,
                        highlightColor = Color.White,
                        isLightSurface = false,
                        tuning = highlightTuning,
                    )
                },
        )

        // Crisp foreground label & icon (<= 0.24x parallax, zero anisotropic distortion)
        Row(
            modifier = Modifier
                .graphicsLayer {
                    val def = state.currentDeformation(size, density, reducedMotion)
                    translationX = def.contentOffsetX
                    translationY = def.contentOffsetY
                    val subtleScale = (1f + (def.scaleX + def.scaleY - 2f) * 0.10f).coerceIn(0.985f, 1.025f)
                    scaleX = subtleScale
                    scaleY = subtleScale
                }
                .padding(horizontal = 22.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (leadingIcon != null) {
                Image(
                    painter = rememberVectorPainter(leadingIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(contentColor),
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(7.dp))
            }
            BasicText(
                text = text,
                style = AmTheme.typography.headline.copy(color = contentColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val SegmentedTrackShape = MochiRoundedRectangle(10.dp)
private val SegmentedThumbShape = MochiRoundedRectangle(8.dp)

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
 * iOS-style segmented control with spring-animated sliding capsule thumb, selection group
 * semantics, keyboard focus ring, and semantic haptic ticks.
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
    val safeSelected = selectedIndex.coerceIn(0, options.lastIndex)
    val haptics = rememberAmHaptics()
    val colors = AmTheme.colors
    val trackInset = AmSegmentedControlDefaults.TrackInset
    val visualTrackHeight = AmSegmentedControlDefaults.VisualTrackHeight
    val innerSegmentHeight = visualTrackHeight - trackInset * 2

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(AmSegmentedControlDefaults.MinTouchHeight)
            .graphicsLayer {
                alpha = if (enabled) 1f else AmSegmentedControlDefaults.DisabledAlpha
            },
        contentAlignment = Alignment.Center,
    ) {
        val innerWidth = (maxWidth - trackInset * 2).coerceAtLeast(0.dp)
        val segmentWidth = innerWidth / options.size
        val thumbOffset by animateDpAsState(
            targetValue = segmentWidth * safeSelected,
            animationSpec = AmMotion.LayoutDpSpring,
            label = "am_segmented_thumb_offset",
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(visualTrackHeight)
                .clip(SegmentedTrackShape)
                .background(colors.surfaceElevated, SegmentedTrackShape),
        )

        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = trackInset + thumbOffset)
                .width(segmentWidth)
                .height(innerSegmentHeight)
                .clip(SegmentedThumbShape)
                .background(colors.surfaceCard, SegmentedThumbShape)
                .border(0.5.dp, colors.glassBorderHighlight, SegmentedThumbShape),
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = trackInset)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, label ->
                key(index) {
                    val isSelected = index == safeSelected
                    val interactionSource = remember { MutableInteractionSource() }
                    val isFocused by interactionSource.collectIsFocusedAsState()
                    val tagModifier = optionTestTag?.invoke(index)?.let { Modifier.testTag(it) } ?: Modifier
                    val focusOutlineModifier = if (isFocused && enabled) {
                        Modifier.border(
                            width = AmSegmentedControlDefaults.FocusOutlineWidth,
                            color = colors.brandText,
                            shape = SegmentedThumbShape,
                        )
                    } else {
                        Modifier
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(tagModifier)
                            .selectable(
                                selected = isSelected,
                                enabled = enabled,
                                role = role,
                                interactionSource = interactionSource,
                                indication = null,
                                onClick = {
                                    if (index != safeSelected) {
                                        haptics.segmentTick()
                                        onSelectIndex(index)
                                    }
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(innerSegmentHeight)
                                .clip(SegmentedThumbShape)
                                .then(focusOutlineModifier)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                text = label,
                                style = AmTheme.typography.subhead.copy(
                                    color = if (isSelected) colors.labelPrimary else colors.labelSecondary,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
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
