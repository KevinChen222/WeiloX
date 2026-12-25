package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.shape.MochiRoundedRectangle

internal val SettingsIconTileShape = MochiRoundedRectangle(6.25.dp)

@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    pageId: String,
    pageTestTag: String,
    listTestTag: String,
    backTestTag: String,
    doneTestTag: String,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    modifier: Modifier = Modifier,
    backContentDescription: String = stringResource(R.string.settings_back),
    content: LazyListScope.() -> Unit,
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pageOverscroll = rememberMochiOverscrollEffect()
    val topBarBackdrop = rememberLiquidBackdrop()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val popoverTracker = LocalSettingsPopoverBackdropTracker.current
    val isScrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val topBarBackdropEnabled = isScrolled || isNavTransitioning || popoverTracker?.isActive == true
    val freezeTopBlur = { isNavTransitioning || popoverTracker?.isActive == true }
    val canSampleTopBar = { !isNavTransitioning && topBarBackdropEnabled }
    val topBlurFadeDistancePx = with(density) { 18.dp.toPx().coerceAtLeast(1f) }
    val topBarBlurAlphaProvider: () -> Float = remember(listState, topBlurFadeDistancePx) {
        {
            when {
                listState.firstVisibleItemIndex > 0 -> 1f
                listState.firstVisibleItemScrollOffset <= 0 -> 0f
                else -> (listState.firstVisibleItemScrollOffset.toFloat() / topBlurFadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    RegisterAutomationScrollContainer(containerId = pageId, listState = listState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag(pageTestTag),
    ) {
        LazyColumn(
            state = listState,
            overscrollEffect = pageOverscroll,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = topBarBackdropEnabled,
                    freezeRecording = freezeTopBlur,
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .mochiContainedScroll(pageOverscroll)
                .testTag(listTestTag),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = 74.dp,
                bottom = navBottomPadding + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
            content = content,
        )

        Box(modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(SettingsSubPageMetrics.SheetScrimHeight),
                baseColor = colors.bgGroupedPrimary,
                alphaProvider = topBarBlurAlphaProvider,
                backdrop = topBarBackdrop,
                enableProgressiveBlur = true,
                canSampleBackdrop = canSampleTopBar,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(colors.labelTertiary.copy(alpha = 0.45f), CircleShape),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(modifier = Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 16.dp)) {
                    val cornerGlassSpec = remember(colors.isDark) {
                        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                    }
                    DetailCornerCircleButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = backContentDescription,
                        testTag = backTestTag,
                        size = 36.dp,
                        canSampleBackdrop = canSampleTopBar,
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Image(
                            painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelPrimary),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Text(
                        text = title,
                        style = AmTheme.typography.navInlineTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = SettingsSubPageMetrics.InlineTitleHorizontalClearance)
                            .testTag("${pageTestTag}_title"),
                    )

                    DetailCornerCircleButton(
                        onClick = onCloseSettings,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = stringResource(R.string.settings_done),
                        testTag = doneTestTag,
                        size = 36.dp,
                        canSampleBackdrop = canSampleTopBar,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Close),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelPrimary),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsCategoryEntryRow(
    title: String,
    iconTint: Color,
    iconContainerColor: Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    iconSpec: WeiloMochiIconSpec? = null,
    iconVector: ImageVector? = null,
    automationTargetId: String? = null,
    protectedFromMutation: Boolean = false,
) {
    val targetModifier = when {
        automationTargetId == null -> Modifier
        protectedFromMutation -> Modifier.uiAutomationTarget(
            targetId = automationTargetId,
            role = "region",
            label = title,
            interactive = false,
        )
        else -> Modifier.automationTarget(
            id = automationTargetId,
            type = AutomationTargetType.BUTTON,
            label = title,
            value = value ?: subtitle,
            onClick = onClick,
        )
    }
    WeiloMochiListRow(
        title = title,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        value = value?.takeIf { it.isNotBlank() },
        trailing = trailing,
        chevron = true,
        leading = {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(iconContainerColor, SettingsIconTileShape),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    iconVector != null -> Image(
                        painter = rememberVectorPainter(iconVector),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(iconTint),
                        modifier = Modifier.size(16.dp),
                    )
                    iconSpec != null -> WeiloMochiIcon(
                        spec = iconSpec,
                        tint = iconTint,
                        size = 16.dp,
                    )
                }
            }
        },
        onClick = onClick,
        modifier = modifier.then(targetModifier).testTag(testTag),
    )
}
