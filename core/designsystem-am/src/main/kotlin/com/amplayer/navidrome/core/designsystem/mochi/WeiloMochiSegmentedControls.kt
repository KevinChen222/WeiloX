package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toPersistentList
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiChipColors
import ui.feice.mochi.basic.MochiChipDefaults
import ui.feice.mochi.basic.MochiChipGroup
import ui.feice.mochi.basic.MochiSegmentedBehavior
import ui.feice.mochi.basic.MochiSegmentedColors
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.MochiSegmentedDefaults
import ui.feice.mochi.basic.MochiSelectFrame
import ui.feice.mochi.basic.MochiSelectFrameDefaults
import ui.feice.mochi.basic.MochiSelectionCheck
import ui.feice.mochi.shape.MochiCapsule

/**
 * Resolves [MochiSegmentedColors] for Light, Dark, OLED Black, and dark translucent glass sheets.
 */
@Composable
fun weiloMochiSegmentedColors(onDarkGlass: Boolean = false): MochiSegmentedColors {
    val base = MochiSegmentedDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiSegmentedColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiSegmentedControl] (full G2 capsule track & thumb,
 * dual-spring trailing stretch, press-hold lift & drag-to-scrub, endpoint rubberband, haptic ticks,
 * and Normal <-> SemiBold text weight crossfade).
 *
 * When [optionTestTag] is supplied, attaches an accessible `selectableGroup` / per-segment
 * `testTag` + keyboard focus ring layer over [MochiSegmentedControl] without intercepting touch
 * events so both Compose UI tests and continuous Mochi drag-scrubbing work together cleanly.
 */
@Composable
fun WeiloMochiSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDarkGlass: Boolean = false,
    height: Dp = 36.dp,
    optionTestTag: ((Int) -> String)? = null,
    role: Role = Role.Tab,
    colors: MochiSegmentedColors = weiloMochiSegmentedColors(onDarkGlass = onDarkGlass),
    behavior: MochiSegmentedBehavior = remember(height) {
        MochiSegmentedDefaults.behavior(height = height)
    },
) {
    if (items.isEmpty()) return
    val safeSelected = selectedIndex.coerceIn(0, items.lastIndex)
    val immutableItems = remember(items) {
        if (items is ImmutableList<String>) items else items.toPersistentList()
    }

    if (optionTestTag == null) {
        MochiSegmentedControl(
            selectedIndex = safeSelected,
            onSelect = onSelect,
            items = immutableItems,
            modifier = modifier,
            enabled = enabled,
            colors = colors,
            behavior = behavior,
        )
        return
    }

    val amColors = AmTheme.colors
    val touchHeight = maxOf(height, 44.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(touchHeight),
        contentAlignment = Alignment.Center,
    ) {
        MochiSegmentedControl(
            selectedIndex = safeSelected,
            onSelect = onSelect,
            items = immutableItems,
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {},
            enabled = enabled,
            colors = colors,
            behavior = behavior,
        )
        Row(
            modifier = Modifier
                .matchParentSize()
                .padding(horizontal = 2.dp)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            immutableItems.forEachIndexed { index, label ->
                key(index) {
                    val isSelected = index == safeSelected
                    val interactionSource = remember { MutableInteractionSource() }
                    val isFocused by interactionSource.collectIsFocusedAsState()
                    val tagModifier = Modifier.testTag(optionTestTag(index))
                    val focusOutlineModifier = if (isFocused && enabled) {
                        Modifier.border(
                            width = 1.5.dp,
                            color = if (onDarkGlass) Color.White else amColors.brandText,
                            shape = MochiCapsule,
                        )
                    } else {
                        Modifier
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(tagModifier)
                            .focusable(enabled = enabled, interactionSource = interactionSource)
                            .semantics {
                                this.role = role
                                this.selected = isSelected
                                this.text = AnnotatedString(label)
                                if (!enabled) {
                                    disabled()
                                } else {
                                    onClick(label = label) {
                                        if (index != safeSelected) {
                                            onSelect(index)
                                        }
                                        true
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isFocused && enabled) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height((height - 4.dp).coerceAtLeast(24.dp))
                                    .then(focusOutlineModifier),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Resolves [MochiChipColors] aligned with WeiloX brand red selection and optional dark-glass contrast.
 */
@Composable
fun weiloMochiChipColors(onDarkGlass: Boolean = false): MochiChipColors {
    val base = MochiChipDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiChipColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiChip] (capsule filter/choice pill with animated
 * selection color, optional drawn checkmark via [showCheck], scroll-yielding press deformation,
 * and [onDarkGlass] sheet legibility).
 */
@Composable
fun WeiloMochiChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showCheck: Boolean = false,
    onDarkGlass: Boolean = false,
    leadingIcon: (@Composable () -> Unit)? = null,
    colors: MochiChipColors = weiloMochiChipColors(onDarkGlass = onDarkGlass),
) {
    MochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        showCheck = showCheck,
        leadingIcon = leadingIcon,
        colors = colors,
    )
}

/**
 * WeiloX-branded thin wrapper over [MochiChipGroup] (horizontal row with automatic edge fade mask
 * and elastic overscroll, or multi-row `FlowRow` when [wrap] is `true`).
 */
@Composable
fun WeiloMochiChipGroup(
    modifier: Modifier = Modifier,
    wrap: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    spacing: Dp = MochiChipDefaults.Spacing,
    bleed: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    MochiChipGroup(
        modifier = modifier,
        wrap = wrap,
        contentPadding = contentPadding,
        spacing = spacing,
        bleed = bleed,
        content = content,
    )
}

/**
 * WeiloX-branded thin wrapper over [MochiSelectFrame] + [MochiSelectionCheck] for selectable visual
 * preview cards (e.g. `AppLauncherIconSelector`, appearance previews).
 *
 * When [label], [subtitle], and [showCheck] are omitted/false, renders [MochiSelectFrame] directly
 * so callers can compose custom surrounding layouts with [WeiloMochiSelectionCheck].
 */
@Composable
fun WeiloMochiSelectFrame(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    subtitle: String? = null,
    showCheck: Boolean = true,
    onDarkGlass: Boolean = false,
    cornerRadius: Dp = MochiSelectFrameDefaults.CornerRadius,
    frameModifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (label == null && subtitle == null && !showCheck) {
        MochiSelectFrame(
            selected = selected,
            onClick = onClick,
            modifier = modifier.then(frameModifier),
            cornerRadius = cornerRadius,
            content = content,
        )
        return
    }
    val amColors = AmTheme.colors
    val labelColor = if (onDarkGlass) Color.White else amColors.labelPrimary
    val subtitleColor = if (onDarkGlass) Color.White.copy(alpha = 0.68f) else amColors.labelSecondary
    val caption1 = AmTheme.typography.caption1
    val labelStyle = remember(caption1, labelColor, selected) {
        caption1.copy(
            color = labelColor,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
    val subtitleStyle = remember(caption1, subtitleColor) {
        caption1.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Normal,
            color = subtitleColor,
        )
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MochiSelectFrame(
            selected = selected,
            onClick = onClick,
            modifier = frameModifier,
            cornerRadius = cornerRadius,
            content = content,
        )
        if (label != null) {
            BasicText(
                text = label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (subtitle != null) {
            BasicText(
                text = subtitle,
                style = subtitleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showCheck) {
            MochiSelectionCheck(selected = selected)
        }
    }
}

/**
 * Standalone wrapper over [MochiSelectionCheck] for custom selectable card layouts.
 */
@Composable
fun WeiloMochiSelectionCheck(
    selected: Boolean,
    modifier: Modifier = Modifier,
) {
    MochiSelectionCheck(selected = selected, modifier = modifier)
}
