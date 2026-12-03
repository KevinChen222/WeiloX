package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

private const val SETTINGS_MENU_OPTION_PREFIX = "opt_"

internal object SettingsLiquidMenuIcons {
    /** Compact iOS-style up/down chevron pair for trailing popup menu triggers. */
    val ChevronUpDown: ImageVector by lazy {
        ImageVector.Builder(
            name = "SettingsChevronUpDown",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.5f, 9.2f)
                lineTo(12f, 4.8f)
                lineTo(16.5f, 9.2f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.5f, 14.8f)
                lineTo(12f, 19.2f)
                lineTo(16.5f, 14.8f)
            }
        }.build()
    }

    /** Crisp checkmark shown next to the active option inside a Liquid Glass selection menu. */
    val Checkmark: ImageVector by lazy {
        ImageVector.Builder(
            name = "SettingsMenuCheckmark",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.4f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.2f, 12.6f)
                lineTo(9.8f, 17.2f)
                lineTo(18.8f, 7.2f)
            }
        }.build()
    }

    /** Empty icon slot preserving horizontal label alignment for unselected menu rows. */
    val EmptySlot: ImageVector by lazy {
        ImageVector.Builder(
            name = "SettingsMenuEmptySlot",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
    }
}

internal fun themeModeDisplayName(mode: AmThemeMode): String = when (mode) {
    AmThemeMode.SYSTEM -> "跟随系统"
    AmThemeMode.LIGHT -> "浅色"
    AmThemeMode.DARK -> "深色"
    AmThemeMode.OLED_BLACK -> "OLED 黑"
}

internal fun <T> buildSettingsLiquidMenuActions(
    options: List<T>,
    current: T,
    label: (T) -> String,
    optionTestTag: ((T) -> String)? = null,
    selectedIcon: ImageVector? = SettingsLiquidMenuIcons.Checkmark,
    unselectedIcon: ImageVector? = SettingsLiquidMenuIcons.EmptySlot,
): ImmutableList<AmContextMenuAction> = options.mapIndexed { index, option ->
    val isSelected = option == current
    AmContextMenuAction(
        id = "$SETTINGS_MENU_OPTION_PREFIX$index",
        label = label(option),
        icon = if (isSelected) selectedIcon else unselectedIcon,
        isActive = isSelected,
        testTag = optionTestTag?.invoke(option),
    )
}.toImmutableList()

internal fun <T> resolveSettingsLiquidMenuSelection(
    options: List<T>,
    actionId: String,
): T? {
    if (!actionId.startsWith(SETTINGS_MENU_OPTION_PREFIX)) return null
    val index = actionId.removePrefix(SETTINGS_MENU_OPTION_PREFIX).toIntOrNull() ?: return null
    return options.getOrNull(index)
}

/**
 * Single-row Settings control with a leading title and a trailing-aligned value label + Liquid
 * Glass popup trigger button supporting both tap-to-open and press-hold-drag selection.
 */
@Composable
internal fun SettingsLiquidActionMenuRow(
    title: String,
    actions: ImmutableList<AmContextMenuAction>,
    onAction: (AmContextMenuAction) -> Unit,
    modifier: Modifier = Modifier,
    currentValue: String? = null,
    trailingIcon: ImageVector = SettingsLiquidMenuIcons.ChevronUpDown,
    rowTestTag: String? = null,
    valueTestTag: String? = null,
    triggerTestTag: String? = null,
    menuPanelTestTag: String? = null,
    anchorId: String? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = true,
    preferredMenuWidthDp: Float = 228f,
) {
    val colors = AmTheme.colors
    val contextMenu = LocalAmContextMenuState.current
    val backdrop = LocalLiquidBackdrop.current
    val view = LocalView.current
    val resolvedAnchorId = anchorId ?: triggerTestTag ?: rowTestTag ?: title
    val triggerContentDescription = if (currentValue.isNullOrBlank()) title else "$title：$currentValue"

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (rowTestTag != null) Modifier.testTag(rowTestTag) else Modifier)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AmTheme.typography.body,
            color = if (enabled) colors.labelPrimary else colors.labelTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        )

        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .then(if (triggerTestTag != null) Modifier.testTag(triggerTestTag) else Modifier)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = triggerContentDescription
                }
                .liquidMenuTrigger(
                    enabled = enabled && actions.isNotEmpty() && contextMenu != null,
                    isInScrollableContainer = isInScrollableContainer,
                    bloomShape = AmShapes.Pill,
                    bloomLiftScale = 1.06f,
                    anchorId = resolvedAnchorId,
                    accessibilityActionLabel = triggerContentDescription,
                    onOpen = { bounds ->
                        val rootHeight = view.height.coerceAtLeast(1).toFloat()
                        val anchorYFraction = if (bounds.isEmpty || !bounds.center.y.isFinite()) {
                            0.5f
                        } else {
                            (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                        }
                        contextMenu?.show(
                            actions = actions,
                            anchorYFraction = anchorYFraction,
                            anchorBoundsInRoot = bounds,
                            anchorId = resolvedAnchorId,
                            backdrop = backdrop,
                            preferredWidthDp = preferredMenuWidthDp,
                            anchorGapDp = 4f,
                            panelTestTag = menuPanelTestTag,
                            onAction = onAction,
                        )
                    },
                )
                .padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!currentValue.isNullOrBlank()) {
                Text(
                    text = currentValue,
                    style = AmTheme.typography.subhead,
                    color = if (enabled) colors.labelSecondary else colors.labelTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier,
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceElevated, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(trailingIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (enabled) colors.labelSecondary else colors.labelTertiary,
                    ),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * Typed option-selection Settings row backed by [SettingsLiquidActionMenuRow].
 * Displays the currently selected value immediately to the left of the trailing trigger button and
 * updates live upon selection.
 */
@Composable
internal fun <T> SettingsLiquidOptionMenuRow(
    title: String,
    options: List<T>,
    current: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    rowTestTag: String? = null,
    valueTestTag: String? = null,
    triggerTestTag: String? = null,
    optionTestTag: ((T) -> String)? = null,
    menuPanelTestTag: String? = null,
    anchorId: String? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = true,
    preferredMenuWidthDp: Float = 228f,
) {
    val currentLabel = label(current)
    val actions = remember(options, current, optionTestTag) {
        buildSettingsLiquidMenuActions(
            options = options,
            current = current,
            label = label,
            optionTestTag = optionTestTag,
        )
    }

    SettingsLiquidActionMenuRow(
        title = title,
        currentValue = currentLabel,
        actions = actions,
        onAction = { action ->
            val selected = resolveSettingsLiquidMenuSelection(options, action.id)
            if (selected != null && selected != current) {
                onSelect(selected)
            }
        },
        modifier = modifier,
        rowTestTag = rowTestTag,
        valueTestTag = valueTestTag,
        triggerTestTag = triggerTestTag,
        menuPanelTestTag = menuPanelTestTag,
        anchorId = anchorId,
        enabled = enabled,
        isInScrollableContainer = isInScrollableContainer,
        preferredMenuWidthDp = preferredMenuWidthDp,
    )
}
