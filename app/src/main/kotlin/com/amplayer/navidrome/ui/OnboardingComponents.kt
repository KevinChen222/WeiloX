package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.plugin.PluginImportUiState
import com.amplayer.navidrome.ui.settings.AppLauncherIcon
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import com.kyant.capsule.ContinuousRoundedRectangle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

internal enum class ShellSessionStage {
    LOADING,
    ONBOARDING,
    SIGNED_IN,
}

internal fun resolveShellSessionStage(
    isSessionReady: Boolean,
    activeServerId: ServerId?,
): ShellSessionStage = when {
    activeServerId != null -> ShellSessionStage.SIGNED_IN
    !isSessionReady -> ShellSessionStage.LOADING
    else -> ShellSessionStage.ONBOARDING
}

/**
 * Renders WeiloX's real default launcher icon (`Launcher8ManW2` / `AppLauncherIcon.DEFAULT`) inside
 * a continuous squircle at the exact Android adaptive-icon viewport scale (`108 / 72`).
 */
@Composable
internal fun WeiloXDefaultBrandLogo(
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
) {
    val colors = AmTheme.colors
    val defaultIcon = AppLauncherIcon.DEFAULT
    val shape = remember(size) { ContinuousRoundedRectangle(size * 0.26f) }
    val borderColor = if (colors.isDark) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }
    Box(
        modifier = modifier
            .size(size)
            .testTag("onboarding_brand_logo")
            .clip(shape)
            .background(colorResource(id = defaultIcon.backgroundColorRes), shape)
            .border(width = 0.75.dp, color = borderColor, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = defaultIcon.foregroundRes),
            contentDescription = stringResource(R.string.app_name),
            modifier = Modifier.requiredSize(size * LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE),
        )
    }
}

/**
 * Top-right Settings entry on Onboarding so first-time users can immediately adjust language,
 * theme, or open ADB Test Session without adding a source first.
 */
@Composable
internal fun OnboardingSettingsButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = AmTheme.colors
    val label = stringResource(R.string.server_onboarding_open_settings_cd)
    val fill = if (colors.isDark) {
        colors.surfaceElevated.copy(alpha = 0.85f)
    } else {
        colors.surfaceCard.copy(alpha = 0.92f)
    }
    Box(
        modifier = modifier
            .size(40.dp)
            .testTag("onboarding_open_settings_button")
            .automationTarget(
                id = "onboarding.open_settings",
                type = AutomationTargetType.BUTTON,
                label = label,
                enabled = enabled,
                onClick = onClick,
            )
            .clip(CircleShape)
            .background(fill, CircleShape)
            .border(0.6.dp, colors.glassBorderHighlight, CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        WeiloMochiIcon(
            spec = WeiloMochiIcons.Settings,
            selected = false,
            tint = if (enabled) colors.labelPrimary else colors.labelTertiary,
            size = 20.dp,
        )
    }
}

/**
 * Multi-line-safe grouped action row for Onboarding and Add Source cards (`maxLines = 2` for titles
 * and `maxLines = 3` for subtitles) preventing cramped ellipsis clipping at large font scales.
 */
@Composable
internal fun OnboardingActionRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    leading: (@Composable () -> Unit)? = null,
    chevron: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (enabled) Modifier else Modifier.alpha(MochiDefaults.DisabledAlpha))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leading != null) {
            leading()
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.Medium),
                color = colors.labelPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MochiTheme.textStyles.subhead,
                    color = colors.labelSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.brandText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (chevron) {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.ChevronForward,
                tint = colors.labelTertiary,
                size = 15.dp,
            )
        }
    }
}

@Composable
internal fun OnboardingIconTile(
    spec: WeiloMochiIconSpec,
    tint: Color,
    selected: Boolean,
) {
    val tileShape = remember { MochiRoundedRectangle(8.dp) }
    val bgAlpha = if (AmTheme.colors.isDark) 0.18f else 0.12f
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(tint.copy(alpha = bgAlpha), tileShape),
        contentAlignment = Alignment.Center,
    ) {
        WeiloMochiIcon(
            spec = spec,
            selected = selected,
            tint = tint,
            size = 18.dp,
        )
    }
}

@Composable
internal fun OnboardingPluginImportPage(
    pluginRuntimeAvailable: Boolean,
    importState: PluginImportUiState,
    lastImportedEnhancerName: String?,
    listState: LazyListState,
    onBack: () -> Unit,
    onImportLocalFile: () -> Unit,
    onImportFromUrl: () -> Unit,
    onDismissError: () -> Unit,
    onDismissEnhancerNotice: () -> Unit,
) {
    val colors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val topBarBackdrop = rememberLiquidBackdrop()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val pluginAccent = if (colors.isDark) Color(0xFF7D7AFF) else Color(0xFF5856D6)
    val actionsEnabled = pluginRuntimeAvailable && !importState.isLoading && !importState.isConfirmingInstall

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag("onboarding_plugin_import_page")
            .automationTarget("onboarding.plugin_import"),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = { isNavTransitioning || importState.pendingPreview != null },
                ),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = topClearance,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "onboarding_plugin_methods") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MochiListSectionHeader(
                        text = stringResource(R.string.server_onboarding_plugin_page_header),
                        color = colors.labelSecondary,
                    )
                    WeiloMochiListCard(animateHeight = false) {
                        OnboardingActionRow(
                            title = stringResource(R.string.plugin_add_from_file),
                            subtitle = stringResource(R.string.server_onboarding_plugin_file_subtitle),
                            leading = {
                                OnboardingIconTile(
                                    spec = WeiloMochiIcons.DocumentText,
                                    tint = colors.brandPrimary,
                                    selected = true,
                                )
                            },
                            enabled = actionsEnabled,
                            onClick = onImportLocalFile,
                            modifier = Modifier
                                .testTag("onboarding_plugin_file_button")
                                .automationTarget("onboarding.plugin_import.file", enabled = actionsEnabled, onClick = onImportLocalFile),
                        )
                        OnboardingActionRow(
                            title = stringResource(R.string.plugin_add_from_url),
                            subtitle = stringResource(R.string.server_onboarding_plugin_url_subtitle),
                            leading = {
                                OnboardingIconTile(
                                    spec = WeiloMochiIcons.Link,
                                    tint = pluginAccent,
                                    selected = false,
                                )
                            },
                            enabled = actionsEnabled,
                            onClick = onImportFromUrl,
                            modifier = Modifier
                                .testTag("onboarding_plugin_url_button")
                                .automationTarget("onboarding.plugin_import.url", enabled = actionsEnabled, onClick = onImportFromUrl),
                        )
                    }
                }
            }

            if (!pluginRuntimeAvailable) {
                item(key = "onboarding_plugin_unavailable") {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.server_onboarding_plugin_runtime_unavailable),
                        tone = WeiloTipBannerTone.Warning,
                    )
                }
            }

            if (importState.isLoading) {
                item(key = "onboarding_plugin_parsing") {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.plugin_import_parsing),
                        tone = WeiloTipBannerTone.Info,
                        icon = { WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary) },
                    )
                }
            }

            if (!importState.errorMessage.isNullOrBlank()) {
                item(key = "onboarding_plugin_error") {
                    WeiloMochiTipBanner(
                        title = importState.errorMessage,
                        tone = WeiloTipBannerTone.Error,
                        onDismiss = onDismissError,
                    )
                }
            }

            if (!lastImportedEnhancerName.isNullOrBlank()) {
                item(key = "onboarding_plugin_enhancer_notice") {
                    WeiloMochiTipBanner(
                        title = stringResource(
                            R.string.server_onboarding_plugin_enhancer_hint,
                            lastImportedEnhancerName,
                        ),
                        tone = WeiloTipBannerTone.Success,
                        onDismiss = onDismissEnhancerNotice,
                    )
                }
            }

            item(key = "onboarding_plugin_disclaimer") {
                WeiloMochiTipBanner(
                    title = stringResource(R.string.plugin_import_disclaimer),
                    tone = WeiloTipBannerTone.Info,
                    modifier = Modifier.testTag("onboarding_plugin_disclaimer_banner"),
                )
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.server_onboarding_import_plugin_title),
            onBack = onBack,
            backTestTag = "onboarding_plugin_back_button",
            backContentDescription = stringResource(R.string.server_settings_back),
            backEnabled = !importState.isLoading && !importState.isConfirmingInstall,
            topBarBackdrop = topBarBackdrop,
        )
    }
}
