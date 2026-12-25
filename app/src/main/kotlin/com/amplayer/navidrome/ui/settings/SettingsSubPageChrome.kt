package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerTopBar
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import ui.feice.mochi.basic.Text as MochiText

/**
 * Shared layout rhythm metrics for Settings, Sources, Plugin Detail, Downloads, Licenses, and
 * Onboarding sub-pages so every screen obeys the same iOS 26 / Mochi spatial cadence.
 */
internal object SettingsSubPageMetrics {
    val HorizontalPadding: Dp = 20.dp
    val SectionSpacing: Dp = 16.dp
    val TopContentExtraGap: Dp = 10.dp
    val BottomClearanceExtra: Dp = 28.dp
    val SheetBottomClearanceExtra: Dp = 56.dp
    val ScrimFadeExtension: Dp = AmTopChromeMetrics.ProgressiveScrimOverhang
    /**
     * Vertical progressive scrim height for sheet headers (grabber + 40dp control row = 58.5dp,
     * plus ~25.5dp soft fade extension below the controls so the scrim dissolves cleanly).
     */
    val SheetScrimHeight: Dp = 84.dp
    val InlineTitleHorizontalClearance: Dp = 56.dp
}

/**
 * Computes the top content padding needed beneath [SettingsSubPageFloatingHeader] for a given
 * [statusBarTop] inset so scrolling cards begin cleanly below the floating Liquid Glass controls.
 */
internal fun computeSettingsSubPageTopClearance(
    statusBarTop: Dp,
    extraGap: Dp = SettingsSubPageMetrics.TopContentExtraGap,
): Dp = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + extraGap

/**
 * Unified floating Liquid Glass + progressive-blur top navigation bar shared across Settings
 * sub-pages (`ServerManagementScreen`, `AddServerScreen`, `LocalSourceDetailScreen`,
 * `PluginDetailScreen`, `OpenSourceLicensesScreen`, and `OnboardingServerScreen` sub-steps).
 *
 * Renders:
 * - [AmTopProgressiveScrim] with live `0.5x` progressive top blur over [topBarBackdrop]
 * - [DetailCornerTopBar] hosting a `44.dp` Liquid Glass [DetailCornerBackButton] on the leading
 *   edge, centered `navInlineTitle` with safe horizontal clearance so titles never collide with
 *   circular pills, and an optional trailing Liquid Glass action slot.
 */
@Composable
internal fun BoxScope.SettingsSubPageFloatingHeader(
    title: String,
    onBack: () -> Unit,
    backTestTag: String,
    topBarBackdrop: LiquidBackdrop?,
    modifier: Modifier = Modifier,
    backContentDescription: String = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.settings_back),
    backEnabled: Boolean = true,
    showBackButton: Boolean = true,
    showInlineTitle: Boolean = true,
    baseColor: Color = AmTheme.colors.bgGroupedPrimary,
    enableProgressiveBlur: Boolean = true,
    scrimAlphaProvider: () -> Float = { 1f },
    canSampleBackdrop: () -> Boolean = { true },
    titleAlphaProvider: (() -> Float)? = null,
    inlineTitleModifier: Modifier = Modifier,
    trailingAction: (@Composable BoxScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeHeight = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }

    Box(
        modifier = modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth(),
    ) {
        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(topChromeHeight + SettingsSubPageMetrics.ScrimFadeExtension),
            baseColor = baseColor,
            alphaProvider = scrimAlphaProvider,
            backdrop = topBarBackdrop,
            enableProgressiveBlur = enableProgressiveBlur,
            canSampleBackdrop = canSampleBackdrop,
        )

        if (showBackButton || showInlineTitle || trailingAction != null) {
            DetailCornerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                if (showBackButton) {
                    DetailCornerBackButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        iconTint = colors.labelPrimary,
                        backdrop = topBarBackdrop,
                        enabled = backEnabled,
                        contentDescription = backContentDescription,
                        testTag = backTestTag,
                        canSampleBackdrop = canSampleBackdrop,
                        modifier = Modifier.align(Alignment.CenterStart),
                    )
                }

                if (showInlineTitle) {
                    MochiText(
                        text = title,
                        style = AmTheme.typography.navInlineTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = SettingsSubPageMetrics.InlineTitleHorizontalClearance)
                            .then(inlineTitleModifier)
                            .then(
                                if (titleAlphaProvider != null) {
                                    Modifier.graphicsLayer { alpha = titleAlphaProvider().coerceIn(0f, 1f) }
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }

                if (trailingAction != null) {
                    trailingAction()
                }
            }
        }
    }
}
