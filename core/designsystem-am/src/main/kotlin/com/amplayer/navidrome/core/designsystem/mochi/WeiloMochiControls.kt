package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonBehavior
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiProgressDefaults
import ui.feice.mochi.basic.MochiSlider
import ui.feice.mochi.basic.MochiSliderColors
import ui.feice.mochi.basic.MochiSliderDefaults
import ui.feice.mochi.basic.MochiStepSlider
import ui.feice.mochi.basic.MochiStepSliderColors
import ui.feice.mochi.basic.MochiStepSliderDefaults
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiSwitchColors
import ui.feice.mochi.basic.MochiSwitchDefaults
import ui.feice.mochi.utils.MochiHapticProfile

/**
 * WeiloX-branded thin wrapper over [MochiButton] (G2 `MochiContinuity` geometry, elastic press
 * deformation, and finger-tracking luminance highlight).
 *
 * - Automatically uses `AmTheme.colors.brandText` on `Outlined` / `Text` styles for WCAG AA light
 *   contrast while keeping `AmTheme.colors.brandPrimary` on `Filled` / `ProminentGlass` surfaces.
 * - Set [yieldToScroll] to `true` when placed inside scrolling forms or lists so vertical drags
 *   never trigger accidental clicks.
 */
@Composable
fun WeiloMochiButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
    yieldToScroll: Boolean = false,
    hapticOnClick: Boolean = false,
    cornerRadius: Dp? = null,
    contentPadding: PaddingValues = MochiButtonDefaults.ContentPadding,
    minHeight: Dp = MochiButtonDefaults.Height,
    colors: MochiButtonColors = weiloMochiButtonColors(style = style, destructive = destructive),
    behavior: MochiButtonBehavior = remember(yieldToScroll) {
        MochiButtonDefaults.behavior(yieldToScroll = yieldToScroll)
    },
    content: @Composable RowScope.() -> Unit,
) {
    val view = LocalView.current
    val wrappedOnClick = remember(onClick, hapticOnClick, view) {
        {
            if (hapticOnClick) {
                AmHaptics.confirm(view)
            }
            onClick()
        }
    }
    MochiButton(
        onClick = wrappedOnClick,
        modifier = modifier,
        enabled = enabled,
        style = style,
        colors = colors,
        cornerRadius = cornerRadius,
        contentPadding = contentPadding,
        minHeight = minHeight,
        behavior = behavior,
        content = content,
    )
}

/**
 * Resolves [MochiButtonColors] aligned with WeiloX brand red, AA text contrast (`brandText`),
 * and destructive semantics.
 */
@Composable
fun weiloMochiButtonColors(
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
): MochiButtonColors {
    val base = MochiButtonDefaults.colors(style)
    val amColors = AmTheme.colors
    return remember(base, amColors, style, destructive) {
        when {
            destructive && (style == MochiButtonStyle.Filled || style == MochiButtonStyle.ProminentGlass) ->
                base.copy(container = amColors.destructive, content = amColors.onBrandPrimary)

            destructive ->
                base.copy(
                    content = amColors.destructive,
                    pressedContainer = amColors.destructive.copy(alpha = 0.12f),
                    glow = amColors.destructive.copy(alpha = 0.20f),
                )

            style == MochiButtonStyle.Outlined || style == MochiButtonStyle.Text ->
                base.copy(
                    content = amColors.brandText,
                    pressedContainer = amColors.brandPrimary.copy(alpha = 0.10f),
                    glow = amColors.brandPrimary.copy(alpha = 0.18f),
                )

            else -> base
        }
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiSwitch] (`64x28dp` track + `38x24dp` G2 capsule
 * thumb, elastic stretch, and midpoint haptic tick).
 *
 * Set [onDarkGlass] to `true` inside dark translucent sheets (such as `HifiDspSheet` or
 * `PlayerExtrasSheet`) so the unchecked track stays crisp over dark blurred album art.
 */
@Composable
fun WeiloMochiSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDarkGlass: Boolean = false,
    useBrandAccent: Boolean = false,
    gel: Float = 0.6f,
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
    colors: MochiSwitchColors = weiloMochiSwitchColors(
        onDarkGlass = onDarkGlass,
        useBrandAccent = useBrandAccent,
    ),
) {
    MochiSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
        gel = gel,
        hapticProfile = hapticProfile,
    )
}

/**
 * Resolves [MochiSwitchColors] keeping iOS 26 system green by default (or WeiloX brand red when
 * [useBrandAccent] is requested) and raising unchecked track legibility on dark glass overlays.
 */
@Composable
fun weiloMochiSwitchColors(
    onDarkGlass: Boolean = false,
    useBrandAccent: Boolean = false,
): MochiSwitchColors {
    val base = MochiSwitchDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass, useBrandAccent) {
        base.copy(
            checkedTrack = if (useBrandAccent) amColors.brandPrimary else base.checkedTrack,
            uncheckedTrack = if (onDarkGlass) Color.White.copy(alpha = 0.24f) else base.uncheckedTrack,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiSlider] (relative touch tracking, vertical scroll
 * yielding, end-stop rubber banding, optional center [origin], and magnetic [detents] haptics).
 */
@Composable
fun WeiloMochiSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
    onValueChangeFinished: (() -> Unit)? = null,
    onDarkGlass: Boolean = false,
    gel: Float = 0.6f,
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
    colors: MochiSliderColors = weiloMochiSliderColors(onDarkGlass = onDarkGlass),
) {
    MochiSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        origin = origin,
        detents = detents,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        gel = gel,
        hapticProfile = hapticProfile,
    )
}

/**
 * Resolves [MochiSliderColors] with WeiloX brand red active track and optional dark-glass contrast.
 */
@Composable
fun weiloMochiSliderColors(onDarkGlass: Boolean = false): MochiSliderColors {
    val base = MochiSliderDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        base.copy(
            activeTrack = amColors.brandPrimary,
            inactiveTrack = if (onDarkGlass) Color.White.copy(alpha = 0.22f) else base.inactiveTrack,
            tick = if (onDarkGlass) Color.White.copy(alpha = 0.45f) else base.tick,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiStepSlider] (`56dp` concentric G2 capsule step bar
 * with tap-to-jump and per-step haptic ticks).
 */
@Composable
fun WeiloMochiStepSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    count: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: MochiStepSliderColors = weiloMochiStepSliderColors(),
) {
    MochiStepSlider(
        value = value,
        onValueChange = onValueChange,
        count = count,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
    )
}

/**
 * Resolves [MochiStepSliderColors] aligned with WeiloX brand red fill and active theme surface.
 */
@Composable
fun weiloMochiStepSliderColors(): MochiStepSliderColors {
    val base = MochiStepSliderDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors) {
        base.copy(
            container = if (amColors.isOled) WeiloOledCardElevatedColor else base.container,
            fill = amColors.brandPrimary,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiActivityIndicator] (8 G2 capsule spokes with smooth
 * clockwise sweep and optional pull-to-refresh [reveal] lambda).
 */
@Composable
fun WeiloMochiActivityIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = MochiProgressDefaults.activityColor(),
    reveal: (() -> Float)? = null,
) {
    MochiActivityIndicator(
        modifier = modifier,
        size = size,
        color = color,
        reveal = reveal,
    )
}
