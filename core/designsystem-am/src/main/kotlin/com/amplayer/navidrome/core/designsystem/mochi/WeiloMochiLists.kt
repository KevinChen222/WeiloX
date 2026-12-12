package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.layout.VerticalAlignmentLine
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListCard
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListDisclosure
import ui.feice.mochi.list.MochiListLeadingStyle
import ui.feice.mochi.list.MochiListPickerRow
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.LocalMochiElevated
import ui.feice.mochi.theme.MochiTheme

private val WeiloOledElevatedListCardColor: Color = Color(0xFF1E1E22)
private val WeiloOledListDividerColor: Color = Color(0x2EFFFFFF)
private val WeiloWarningOrangeLight: Color = Color(0xFFFF8D28)
private val WeiloWarningOrangeDark: Color = Color(0xFFFF9230)

/**
 * Propagates `onDarkGlass` from an enclosing [WeiloMochiListSection] or [WeiloMochiListCard]
 * down to nested rows, disclosures, and tip banners.
 */
val LocalWeiloListOnDarkGlass: ProvidableCompositionLocal<Boolean> =
    staticCompositionLocalOf { false }

/**
 * Direct-child [ColumnScope] adapter passed to [WeiloMochiListSection], [WeiloMochiListCard], and
 * [WeiloMochiListDisclosure] content lambdas without inserting an intermediate `Column` layout node,
 * preserving Mochi's per-row hairline dividers, press-adjacent divider fading, and concentric edge
 * highlight clipping.
 */
private object WeiloListDirectColumnScope : ColumnScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Horizontal): Modifier = this
    override fun Modifier.alignBy(alignmentLine: VerticalAlignmentLine): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (Measured) -> Int): Modifier = this
}

/**
 * Semantic tone for [WeiloMochiTipBanner] persistent inline status/warning/error banners.
 */
enum class WeiloTipBannerTone {
    Info,
    Success,
    Warning,
    Error,
}

/**
 * Resolved color tokens for [WeiloMochiTipBanner].
 */
@Immutable
data class WeiloTipBannerColors(
    val container: Color,
    val border: Color,
    val icon: Color,
    val title: Color,
    val message: Color,
    val dismissIcon: Color,
)

/**
 * Pure helper resolving [MochiListColors] across Light, Dark, OLED Black (`#0C0C0E` card depth,
 * `#1E1E22` when elevated inside `#16161A` OLED sheets), and translucent dark-glass panels.
 */
fun resolveWeiloMochiListColors(
    base: MochiListColors,
    amColors: AmColors,
    elevated: Boolean = false,
    onDarkGlass: Boolean = false,
): MochiListColors {
    if (onDarkGlass) {
        return MochiListColors(
            container = Color.White.copy(alpha = 0.09f),
            content = Color.White.copy(alpha = 0.96f),
            secondary = Color.White.copy(alpha = 0.64f),
            divider = Color.White.copy(alpha = 0.14f),
            highlight = Color.White.copy(alpha = 0.14f),
            accent = AmDarkColors.brandPrimary,
            destructive = AmDarkColors.destructive,
            chevron = Color.White.copy(alpha = 0.42f),
        )
    }
    val container = when {
        amColors.isOled -> if (elevated) WeiloOledElevatedListCardColor else WeiloOledCardSurfaceColor
        amColors.isDark -> if (elevated) amColors.surfaceElevated else amColors.surfaceCard
        else -> amColors.surfaceCard
    }
    return MochiListColors(
        container = container,
        content = amColors.labelPrimary,
        secondary = amColors.labelSecondary,
        divider = if (amColors.isOled) WeiloOledListDividerColor else base.divider,
        highlight = if (amColors.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f),
        accent = amColors.brandPrimary,
        destructive = amColors.destructive,
        chevron = amColors.labelTertiary,
    )
}

/**
 * Remembers theme-aligned [MochiListColors] for [WeiloMochiListSection], [WeiloMochiListCard],
 * [WeiloMochiListRow], and [WeiloMochiListDisclosure].
 */
@Composable
fun weiloMochiListColors(
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    elevated: Boolean = LocalMochiElevated.current,
): MochiListColors {
    val base = MochiListDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, elevated, onDarkGlass) {
        resolveWeiloMochiListColors(
            base = base,
            amColors = amColors,
            elevated = elevated,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * Pure helper resolving [WeiloTipBannerColors] for [WeiloMochiTipBanner] across Light, Dark,
 * OLED Black, and dark translucent glass sheets.
 */
fun resolveWeiloTipBannerColors(
    amColors: AmColors,
    tone: WeiloTipBannerTone = WeiloTipBannerTone.Info,
    elevated: Boolean = false,
    onDarkGlass: Boolean = false,
): WeiloTipBannerColors {
    val isDarkSurface = onDarkGlass || amColors.isDark
    val accent = when (tone) {
        WeiloTipBannerTone.Info -> if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandPrimary
        WeiloTipBannerTone.Success -> if (isDarkSurface) WeiloSwitchGreenDark else WeiloSwitchGreenLight
        WeiloTipBannerTone.Warning -> if (isDarkSurface) WeiloWarningOrangeDark else WeiloWarningOrangeLight
        WeiloTipBannerTone.Error -> if (onDarkGlass) AmDarkColors.destructive else amColors.destructive
    }
    val container = when {
        onDarkGlass && tone == WeiloTipBannerTone.Info -> Color.White.copy(alpha = 0.10f)
        onDarkGlass -> accent.copy(alpha = 0.18f)
        tone == WeiloTipBannerTone.Info && amColors.isOled ->
            if (elevated) WeiloOledElevatedListCardColor else WeiloOledCardSurfaceColor
        tone == WeiloTipBannerTone.Info && amColors.isDark ->
            if (elevated) amColors.surfaceElevated else amColors.surfaceCard
        tone == WeiloTipBannerTone.Info -> amColors.surfaceCard
        amColors.isOled -> accent.copy(alpha = 0.15f)
        amColors.isDark -> accent.copy(alpha = 0.16f)
        else -> accent.copy(alpha = 0.10f)
    }
    val border = when {
        onDarkGlass && tone == WeiloTipBannerTone.Info -> Color.White.copy(alpha = 0.14f)
        tone == WeiloTipBannerTone.Info && amColors.isOled -> WeiloOledListDividerColor
        tone == WeiloTipBannerTone.Info -> amColors.separatorHairline.copy(alpha = 0.35f)
        else -> accent.copy(alpha = if (isDarkSurface) 0.34f else 0.24f)
    }
    val titleColor = when {
        onDarkGlass -> Color.White.copy(alpha = 0.96f)
        tone == WeiloTipBannerTone.Error && !amColors.isDark -> amColors.destructive
        else -> amColors.labelPrimary
    }
    val messageColor = if (onDarkGlass) Color.White.copy(alpha = 0.72f) else amColors.labelSecondary
    val dismissColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary
    return WeiloTipBannerColors(
        container = container,
        border = border,
        icon = accent,
        title = titleColor,
        message = messageColor,
        dismissIcon = dismissColor,
    )
}

/**
 * Remembers [WeiloTipBannerColors] for [WeiloMochiTipBanner].
 */
@Composable
fun weiloTipBannerColors(
    tone: WeiloTipBannerTone = WeiloTipBannerTone.Info,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    elevated: Boolean = LocalMochiElevated.current,
): WeiloTipBannerColors {
    val amColors = AmTheme.colors
    return remember(amColors, tone, elevated, onDarkGlass) {
        resolveWeiloTipBannerColors(
            amColors = amColors,
            tone = tone,
            elevated = elevated,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded iOS 26 inset-grouped list section wrapping [MochiListSection] (`26.dp` G2 corners,
 * `OLED_BLACK` `#0C0C0E` card depth, and translucent dark-glass container when [onDarkGlass] is `true`).
 *
 * [animateHeight] defaults to `false` so sections hosted inside `LazyColumn` items incur zero
 * `AnimateHeightNode` / clip churn during scrolling; opt in with `animateHeight = true` only on
 * static non-lazy cards whose height animates smoothly without competing inner disclosures.
 */
@Composable
fun WeiloMochiListSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    animateHeight: Boolean = false,
    onDarkGlass: Boolean = false,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalWeiloListOnDarkGlass provides onDarkGlass) {
        MochiListSection(
            modifier = modifier,
            header = header,
            footer = footer,
            colors = colors,
            animateHeight = animateHeight,
        ) {
            with(WeiloListDirectColumnScope) { content() }
        }
    }
}

/**
 * Headerless/footerless iOS 26 grouped list card wrapping [MochiListCard] (`26.dp` G2 corners).
 * [animateHeight] defaults to `false` for scroll-safe `LazyColumn` usage.
 */
@Composable
fun WeiloMochiListCard(
    modifier: Modifier = Modifier,
    showDividers: Boolean = true,
    animateHeight: Boolean = false,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(LocalWeiloListOnDarkGlass provides onDarkGlass) {
        MochiListCard(
            modifier = modifier,
            colors = colors,
            showDividers = showDividers,
            animateHeight = animateHeight,
        ) {
            with(WeiloListDirectColumnScope) { content() }
        }
    }
}

/**
 * WeiloX-branded iOS 26 grouped list row wrapping [MochiListRow] (`52.dp` min height, `70ms`
 * scroll-safe press highlight that fades adjacent dividers, built-in vector chevron, and full
 * `testTag` preservation on the root semantic node).
 *
 * Pass [checked] as `true` / `false` for single-choice radio/option rows, or leave it `null` for
 * standard navigation/value/control rows.
 */
@Composable
fun WeiloMochiListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    chevron: Boolean = false,
    checked: Boolean? = null,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    loading: Boolean = false,
    leadingStyle: MochiListLeadingStyle = MochiListLeadingStyle.Tile,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
    onClick: (() -> Unit)? = null,
) {
    val rowModifier = if (checked == false) {
        modifier.semantics { selected = false }
    } else {
        modifier
    }
    MochiListRow(
        title = title,
        modifier = rowModifier,
        onClick = onClick,
        subtitle = subtitle,
        value = value,
        leading = leading,
        trailing = trailing,
        chevron = chevron,
        checked = checked == true,
        loading = loading,
        enabled = enabled,
        destructive = destructive,
        colors = colors,
        leadingStyle = leadingStyle,
    )
}

/**
 * WeiloX-branded text action row inside a [WeiloMochiListSection] / [WeiloMochiListCard],
 * wrapping [MochiListButton].
 */
@Composable
fun WeiloMochiListButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    centered: Boolean = false,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
) {
    MochiListButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        destructive = destructive,
        centered = centered,
        colors = colors,
    )
}

/**
 * WeiloX-branded menu picker row wrapping [MochiListPickerRow] (converts `List<String>` via
 * `toImmutableList()` and inherits [onDarkGlass] list colors).
 */
@Composable
fun WeiloMochiListPickerRow(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    leadingStyle: MochiListLeadingStyle = MochiListLeadingStyle.Tile,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
) {
    val immutableOptions = remember(options) { options.toImmutableList() }
    MochiListPickerRow(
        title = title,
        options = immutableOptions,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        leading = leading,
        enabled = enabled,
        colors = colors,
        leadingStyle = leadingStyle,
    )
}

/**
 * WeiloX-branded expandable disclosure group wrapping [MochiListDisclosure] (smooth rotating
 * chevron and fade-out child reveal).
 *
 * Callers hosting this inside a [WeiloMochiListSection] should set `animateHeight = false` on the
 * enclosing section when inner content runs its own height transition or resides in a `LazyColumn`.
 */
@Composable
fun WeiloMochiListDisclosure(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailingLabel: String? = null,
    leading: (@Composable () -> Unit)? = null,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    colors: MochiListColors = weiloMochiListColors(onDarkGlass = onDarkGlass),
    content: @Composable ColumnScope.() -> Unit,
) {
    MochiListDisclosure(
        title = title,
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        modifier = modifier,
        subtitle = subtitle,
        value = trailingLabel,
        leading = leading,
        colors = colors,
    ) {
        with(WeiloListDirectColumnScope) { content() }
    }
}

/**
 * Persistent inline status, warning, or error banner aligned with `MochiTipCard` (`22.dp` G2
 * corners, `MochiBlurVisibility` reveal, optional action button, and optional dismiss control).
 *
 * Use for persistent status notices or retryable errors that must NOT become auto-dismissing toasts
 * (e.g. offline mode banner, direct-bypass DSP warning, refresh error with retry, form validation).
 */
@Composable
fun WeiloMochiTipBanner(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    tone: WeiloTipBannerTone = WeiloTipBannerTone.Info,
    visible: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
    showDefaultIcon: Boolean = true,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    onDarkGlass: Boolean = LocalWeiloListOnDarkGlass.current,
    colors: WeiloTipBannerColors = weiloTipBannerColors(tone = tone, onDarkGlass = onDarkGlass),
) {
    val bodyStyle = MochiTheme.textStyles.body
    val titleStyle = remember(bodyStyle) { bodyStyle.copy(fontWeight = FontWeight.SemiBold) }
    val bannerShape: Shape = remember { MochiRoundedRectangle(22.dp) }
    val defaultIconSpec = when (tone) {
        WeiloTipBannerTone.Info -> WeiloMochiIcons.InfoCircle
        WeiloTipBannerTone.Success -> WeiloMochiIcons.CheckmarkCircle
        WeiloTipBannerTone.Warning -> WeiloMochiIcons.Warning
        WeiloTipBannerTone.Error -> WeiloMochiIcons.Warning
    }

    MochiBlurVisibility(visible = visible, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.container, bannerShape)
                .border(width = 0.75.dp, color = colors.border, shape = bannerShape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null || showDefaultIcon) {
                CompositionLocalProvider(LocalContentColor provides colors.icon) {
                    Box(modifier = Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                        if (icon != null) {
                            icon()
                        } else {
                            WeiloMochiIcon(
                                spec = defaultIconSpec,
                                selected = true,
                                tint = colors.icon,
                                size = 20.dp,
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    color = colors.title,
                )
                if (!message.isNullOrBlank()) {
                    Text(
                        text = message,
                        style = MochiTheme.textStyles.subhead,
                        color = colors.message,
                    )
                }
            }
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                WeiloMochiButton(
                    onClick = onAction,
                    style = MochiButtonStyle.Tonal,
                    destructive = tone == WeiloTipBannerTone.Error,
                    onDarkGlass = onDarkGlass,
                    minHeight = 32.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }
            if (onDismiss != null) {
                WeiloMochiIconButton(
                    onClick = onDismiss,
                    contentDescription = androidx.compose.ui.res.stringResource(
                        com.amplayer.navidrome.core.designsystem.R.string.mochi_banner_dismiss,
                    ),
                    style = MochiButtonStyle.Text,
                    onDarkGlass = onDarkGlass,
                    size = 28.dp,
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Close,
                        tint = colors.dismissIcon,
                        size = 14.dp,
                    )
                }
            }
        }
    }
}
