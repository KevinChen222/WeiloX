package com.amplayer.navidrome.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import ui.feice.mochi.basic.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.glow.mochiPressGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.shape.MochiCapsule

private const val SETTINGS_MENU_OPTION_PREFIX = "opt_"

/**
 * Shared menu-slot alignment placeholder and pure-JVM test fallback vector for non-Composable
 * menu builders. Every `@Composable` call site supplies resolved [WeiloMochiIcons] vectors directly.
 */
internal object MenuAlignmentIcons {
    /** Empty 24dp icon slot preserving horizontal label alignment for unselected menu rows. */
    val EmptySlot: ImageVector by lazy {
        ImageVector.Builder(
            name = "MenuEmptySlot",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
    }

    /** Fallback checkmark used only when menu builders are called outside Composition (e.g. JVM tests). */
    val FallbackCheckmark: ImageVector by lazy {
        ImageVector.Builder(
            name = "MenuFallbackCheckmark",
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
}

@androidx.annotation.StringRes
internal fun themeModeLabelRes(mode: AmThemeMode): Int = when (mode) {
    AmThemeMode.SYSTEM -> com.amplayer.navidrome.R.string.settings_theme_mode_system
    AmThemeMode.LIGHT -> com.amplayer.navidrome.R.string.settings_theme_mode_light
    AmThemeMode.DARK -> com.amplayer.navidrome.R.string.settings_theme_mode_dark
    AmThemeMode.OLED_BLACK -> com.amplayer.navidrome.R.string.settings_theme_mode_oled
}

internal fun themeModeDisplayName(mode: AmThemeMode): String = when (mode) {
    AmThemeMode.SYSTEM -> "Follow System"
    AmThemeMode.LIGHT -> "Light"
    AmThemeMode.DARK -> "Dark"
    AmThemeMode.OLED_BLACK -> "OLED Black"
}

internal fun <T> buildSettingsLiquidMenuActions(
    options: List<T>,
    current: T,
    label: (T) -> String,
    optionTestTag: ((T) -> String)? = null,
    selectedIcon: ImageVector? = MenuAlignmentIcons.FallbackCheckmark,
    unselectedIcon: ImageVector? = MenuAlignmentIcons.EmptySlot,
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
    trailingIcon: ImageVector = WeiloMochiIcons.chevronExpand(),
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
    val reduceMotion = mochiReduceMotion()
    val resolvedAnchorId = anchorId ?: triggerTestTag ?: rowTestTag ?: title
    val triggerContentDescription = if (currentValue.isNullOrBlank()) {
        title
    } else {
        stringResource(R.string.settings_menu_row_value_description, title, currentValue)
    }
    val interactive = enabled && actions.isNotEmpty() && contextMenu != null
    val glowState = rememberMochiGlowState()
    val valueScaleSpring = rememberScaledMochiSpring(AmMotion.Settle)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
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

        Box(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .then(if (triggerTestTag != null) Modifier.testTag(triggerTestTag) else Modifier)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = triggerContentDescription
                }
                .liquidMenuTrigger(
                    enabled = interactive,
                    isInScrollableContainer = isInScrollableContainer,
                    bloomShape = MochiCapsule,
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
                            panelTestTag = menuPanelTestTag,
                            onAction = onAction,
                        )
                    },
                ),
            contentAlignment = Alignment.CenterEnd,
        ) {
            // Mochi Detach picker capsule (`34dp` G2 pill, current value + chevronExpand, fingertip glow)
            Row(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(MochiCapsule)
                    .background(
                        color = if (enabled) colors.surfaceElevated else colors.surfaceElevated.copy(alpha = 0.55f),
                        shape = MochiCapsule,
                    )
                    .then(
                        if (interactive && !reduceMotion) {
                            Modifier.mochiPressGlow(state = glowState, shape = MochiCapsule)
                        } else {
                            Modifier
                        },
                    )
                    .border(
                        width = 0.5.dp,
                        color = colors.glassBorderHighlight,
                        shape = MochiCapsule,
                    )
                    .padding(
                        start = if (!currentValue.isNullOrBlank()) 12.dp else 10.dp,
                        end = 10.dp,
                        top = 6.dp,
                        bottom = 6.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!currentValue.isNullOrBlank()) {
                    AnimatedContent(
                        targetState = currentValue,
                        transitionSpec = {
                            if (reduceMotion) {
                                fadeIn(AmMotion.Fade) togetherWith fadeOut(AmMotion.FadeOut)
                            } else {
                                (fadeIn(AmMotion.Fade) + scaleIn(valueScaleSpring, initialScale = 0.94f)) togetherWith
                                    (fadeOut(AmMotion.FadeOut) + scaleOut(valueScaleSpring, targetScale = 0.94f))
                            }
                        },
                        label = "settings_picker_value",
                    ) { valueText ->
                        Text(
                            text = valueText,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (enabled) colors.labelPrimary else colors.labelTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier,
                        )
                    }
                }
                Image(
                    painter = rememberVectorPainter(trailingIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (enabled) colors.labelSecondary else colors.labelTertiary,
                    ),
                    modifier = Modifier.size(13.dp),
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
    val checkmarkIcon = WeiloMochiIcons.checkmark()
    val actions = remember(options, current, optionTestTag, checkmarkIcon) {
        buildSettingsLiquidMenuActions(
            options = options,
            current = current,
            label = label,
            optionTestTag = optionTestTag,
            selectedIcon = checkmarkIcon,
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
