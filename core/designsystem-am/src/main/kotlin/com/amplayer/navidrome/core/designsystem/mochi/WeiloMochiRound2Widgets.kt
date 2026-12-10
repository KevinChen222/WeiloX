package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.basic.MochiHoldButton
import ui.feice.mochi.basic.MochiHoldButtonColors
import ui.feice.mochi.basic.MochiHoldButtonDefaults
import ui.feice.mochi.basic.MochiSliderColors
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListSliderRow
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.MochiHapticProfile

/**
 * Default geometry tokens shared by [WeiloMochiListSliderRow], aligned with [MochiListSliderRow]
 * (`16.dp` horizontal inset, `15.dp` top inset, and `5.dp` bottom inset without supporting text to
 * compensate for the `10.dp` transparent touch cushion inside `MochiSlider`'s `44.dp` track box).
 */
object WeiloMochiListSliderRowDefaults {
    val SliderBottomPadding: Dp = 5.dp

    fun contentPadding(hasSupportingText: Boolean): PaddingValues = PaddingValues(
        start = MochiListDefaults.RowPadding,
        end = MochiListDefaults.RowPadding,
        top = MochiListDefaults.RowVerticalPadding,
        bottom = if (hasSupportingText) MochiListDefaults.RowVerticalPadding else SliderBottomPadding,
    )
}

/**
 * Pure helper resolving [MochiHoldButtonColors] for inline hold-to-confirm destructive or
 * brand-accented actions across Light, Dark, OLED Black, and translucent dark-glass sheets.
 */
fun resolveWeiloMochiHoldButtonColors(
    amColors: AmColors,
    destructive: Boolean = true,
    onDarkGlass: Boolean = false,
): MochiHoldButtonColors {
    val tint = when {
        destructive && onDarkGlass -> AmDarkColors.destructive
        destructive -> amColors.destructive
        onDarkGlass -> AmDarkColors.brandPrimary
        else -> amColors.brandPrimary
    }
    val isDarkSurface = onDarkGlass || amColors.isDark
    return MochiHoldButtonColors(
        container = tint.copy(alpha = if (isDarkSurface) 0.20f else 0.12f),
        content = if (destructive || onDarkGlass) tint else amColors.brandText,
        progress = tint.copy(alpha = if (isDarkSurface) 0.42f else 0.26f),
    )
}

/**
 * Remembers theme-aligned [MochiHoldButtonColors] for [WeiloMochiHoldButton].
 */
@Composable
fun weiloMochiHoldButtonColors(
    destructive: Boolean = true,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
): MochiHoldButtonColors {
    val amColors = AmTheme.colors
    return remember(amColors, destructive, onDarkGlass) {
        resolveWeiloMochiHoldButtonColors(
            amColors = amColors,
            destructive = destructive,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded inline hold-to-confirm capsule button wrapping [MochiHoldButton].
 *
 * Features left-to-right linear fill progress, 10-step progressive haptic ticks, threshold confirm
 * haptic, spring cancel rebound on early release, claimed press deformation without scroll fights,
 * and automatic [onDarkGlass] / [destructive] contrast calibration.
 */
@Composable
fun WeiloMochiHoldButton(
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = true,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    holdMillis: Int = MochiHoldButtonDefaults.HoldMillis,
    minHeight: Dp = MochiHoldButtonDefaults.Height,
    colors: MochiHoldButtonColors = weiloMochiHoldButtonColors(
        destructive = destructive,
        onDarkGlass = onDarkGlass,
    ),
    content: @Composable RowScope.() -> Unit,
) {
    val sizedModifier = if (minHeight != MochiHoldButtonDefaults.Height) {
        modifier.heightIn(min = minHeight)
    } else {
        modifier
    }
    MochiHoldButton(
        onConfirm = onConfirm,
        modifier = sizedModifier,
        enabled = enabled,
        holdMillis = holdMillis,
        colors = colors,
        content = content,
    )
}

/**
 * WeiloX-branded iOS 26 list slider row aligned with [MochiListSliderRow] geometry.
 *
 * Delegates directly to native [MochiListSliderRow] when standard list-row defaults are used (no
 * dark-glass palette override, no custom [headerTrailing] slot, no custom [valueColor], no extra
 * [sliderModifier], and default list padding). When custom trailing header content (such as
 * `MochiCounterText` + an inline Reset action), slider `testTag`/semantics, dark-glass contrast, or
 * custom inset padding is requested, renders the identical [MochiListDefaults] stacked/inline
 * geometry backed by [WeiloMochiSlider].
 */
@Composable
fun WeiloMochiListSliderRow(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    title: String? = null,
    valueText: String? = null,
    supportingText: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    headerTrailing: (@Composable RowScope.() -> Unit)? = null,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
    onValueChangeFinished: (() -> Unit)? = null,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
    sliderColors: MochiSliderColors = weiloMochiSliderColors(onDarkGlass = onDarkGlass),
    valueColor: Color = Color.Unspecified,
    contentPadding: PaddingValues? = null,
    sliderModifier: Modifier = Modifier,
    gel: Float = 0.6f,
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
) {
    val cleanValue = if (valueRange.start <= valueRange.endInclusive && !value.isNaN()) {
        value.coerceIn(valueRange)
    } else {
        valueRange.start
    }
    val canUseNativeRow = !onDarkGlass &&
        headerTrailing == null &&
        valueColor == Color.Unspecified &&
        contentPadding == null &&
        sliderModifier === Modifier

    if (canUseNativeRow) {
        MochiListSliderRow(
            value = cleanValue,
            onValueChange = onValueChange,
            modifier = modifier,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            leading = leading,
            trailing = trailing,
            colors = colors,
            origin = origin,
            gel = gel,
            detents = detents,
            title = title,
            valueText = valueText,
            supportingText = supportingText,
            onValueChangeFinished = onValueChangeFinished,
            hapticProfile = hapticProfile,
        )
        return
    }

    val hasHeader = title != null || headerTrailing != null || valueText != null
    val hasSupporting = !supportingText.isNullOrBlank()
    val resolvedPadding = contentPadding ?: WeiloMochiListSliderRowDefaults.contentPadding(hasSupporting)

    if (!hasHeader && !hasSupporting) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = MochiListDefaults.RowMinHeight)
                .padding(resolvedPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.secondary) {
                leading?.invoke()
                WeiloMochiSlider(
                    value = cleanValue,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .weight(1f)
                        .then(sliderModifier),
                    enabled = enabled,
                    valueRange = valueRange,
                    steps = steps,
                    origin = origin,
                    detents = detents,
                    onValueChangeFinished = onValueChangeFinished,
                    onDarkGlass = onDarkGlass,
                    gel = gel,
                    hapticProfile = hapticProfile,
                    colors = sliderColors,
                )
                trailing?.invoke()
            }
        }
        return
    }

    val alpha = if (enabled) 1f else MochiDefaults.DisabledAlpha
    val resolvedValueColor = if (valueColor == Color.Unspecified) colors.secondary else valueColor

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(resolvedPadding),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (hasHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (headerTrailing != null) 8.dp else 12.dp),
            ) {
                if (title != null) {
                    Text(
                        text = title,
                        style = AmTheme.typography.body,
                        color = colors.content.copy(alpha = alpha),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (headerTrailing == null && valueText != null) {
                            Modifier
                                .weight(1f)
                                .alignByBaseline()
                        } else {
                            Modifier.weight(1f)
                        },
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (headerTrailing != null) {
                    headerTrailing()
                } else if (valueText != null) {
                    Text(
                        text = valueText,
                        style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        color = resolvedValueColor.copy(alpha = alpha),
                        maxLines = 1,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides colors.secondary) {
                leading?.invoke()
                WeiloMochiSlider(
                    value = cleanValue,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .weight(1f)
                        .then(sliderModifier),
                    enabled = enabled,
                    valueRange = valueRange,
                    steps = steps,
                    origin = origin,
                    detents = detents,
                    onValueChangeFinished = onValueChangeFinished,
                    onDarkGlass = onDarkGlass,
                    gel = gel,
                    hapticProfile = hapticProfile,
                    colors = sliderColors,
                )
                trailing?.invoke()
            }
        }

        if (hasSupporting) {
            Text(
                text = supportingText.orEmpty(),
                style = MochiTheme.textStyles.footnote,
                color = colors.secondary.copy(alpha = alpha),
                maxLines = 3,
            )
        }
    }
}
