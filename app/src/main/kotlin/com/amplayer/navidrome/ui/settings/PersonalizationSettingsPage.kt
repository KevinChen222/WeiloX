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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.common.TrackSwipeActionMath
import com.amplayer.navidrome.ui.home.HomeSectionEditorSheet
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

/**
 * Secondary sub-page inside Settings for Personalization & customization preferences.
 *
 * Mirrors [HifiDspSettingsPage] chrome (pinned progressive-blur top bar with Liquid Glass back and
 * close pills, `SettingsSubPageMetrics`, and Mochi grouped sections) and is structured as modular
 * `LazyColumn` items so additional customization sections (Home Sections, Cloud Queue Sync, etc.)
 * can be appended cleanly without cluttering root Settings.
 */
@Composable
internal fun PersonalizationSettingsPage(
    swipeRightAction: TrackSwipeAction,
    swipeLeftAction: TrackSwipeAction,
    onSelectSwipeRightAction: (TrackSwipeAction) -> Unit,
    onSelectSwipeLeftAction: (TrackSwipeAction) -> Unit,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    homeSectionOrder: ImmutableList<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    hiddenHomeSections: ImmutableSet<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    onToggleHomeSection: (HomeSectionKey) -> Unit = {},
    onSetHomeSectionOrder: (List<HomeSectionKey>) -> Unit = {},
    onResetHomeSectionsToDefault: () -> Unit = {},
    cloudQueueSyncEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED,
    cloudQueueAutoResumeEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED,
    onSetCloudQueueSyncEnabled: (Boolean) -> Unit = {},
    onSetCloudQueueAutoResumeEnabled: (Boolean) -> Unit = {},
    predictiveBackEnabled: Boolean = AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED,
    onSetPredictiveBackEnabled: (Boolean) -> Unit = {},
    pinnedBottomBarTabs: ImmutableList<AmTabDestination> = persistentListOf(),
    onTogglePinnedBottomBarTab: (AmTabDestination) -> Unit = {},
    onSetPinnedBottomBarTabs: (List<AmTabDestination>) -> Unit = {},
    onResetPinnedBottomBarTabs: () -> Unit = {},
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pageOverscroll = rememberMochiOverscrollEffect()
    val topBarBackdrop = rememberLiquidBackdrop()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val popoverTracker = LocalSettingsPopoverBackdropTracker.current
    var showHomeSectionEditor by rememberSaveable { mutableStateOf(false) }
    var showBottomBarEditor by rememberSaveable { mutableStateOf(false) }
    val isScrolled by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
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
    RegisterAutomationScrollContainer(containerId = "settings.personalization", listState = listState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag("settings_personalization_page"),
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
                .testTag("settings_personalization_list"),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = 74.dp,
                bottom = navBottomPadding + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "personalization_track_swipe_gestures") {
                TrackSwipeGesturesSettingsSection(
                    swipeRightAction = swipeRightAction,
                    swipeLeftAction = swipeLeftAction,
                    onSelectSwipeRightAction = onSelectSwipeRightAction,
                    onSelectSwipeLeftAction = onSelectSwipeLeftAction,
                )
            }

            item(key = "personalization_predictive_back") {
                PredictiveBackSettingsSection(
                    predictiveBackEnabled = predictiveBackEnabled,
                    onSetPredictiveBackEnabled = onSetPredictiveBackEnabled,
                )
            }

            item(key = "personalization_home_sections") {
                val enabledCount = remember(hiddenHomeSections) {
                    HomeSectionKey.entries.count { it !in hiddenHomeSections }
                }
                HomeScreenSettingsSection(
                    enabledCount = enabledCount,
                    totalCount = HomeSectionKey.entries.size,
                    onOpenHomeSectionEditor = { showHomeSectionEditor = true },
                )
            }

            item(key = "personalization_bottom_bar") {
                BottomBarSettingsSection(
                    pinnedCount = pinnedBottomBarTabs.size,
                    maxExtraCount = AmTabDestination.MAX_EXTRA_PINNED_TABS,
                    onOpenBottomBarEditor = { showBottomBarEditor = true },
                )
            }

            item(key = "personalization_cloud_queue") {
                CloudPlayQueueSettingsSection(
                    cloudQueueSyncEnabled = cloudQueueSyncEnabled,
                    cloudQueueAutoResumeEnabled = cloudQueueAutoResumeEnabled,
                    onSetCloudQueueSyncEnabled = onSetCloudQueueSyncEnabled,
                    onSetCloudQueueAutoResumeEnabled = onSetCloudQueueAutoResumeEnabled,
                )
            }
        }

        // Pinned top navigation bar aligned with SettingsCenterScreen & HifiDspSettingsPage chrome
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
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
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 10.dp),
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
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .padding(horizontal = 16.dp),
                ) {
                    val cornerGlassSpec = remember(colors.isDark) {
                        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                    }
                    DetailCornerCircleButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = stringResource(R.string.settings_personalization_back_desc),
                        testTag = "personalization_back_button",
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
                        text = stringResource(R.string.settings_personalization_title),
                        style = AmTheme.typography.navInlineTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = SettingsSubPageMetrics.InlineTitleHorizontalClearance)
                            .testTag("personalization_title"),
                    )

                    DetailCornerCircleButton(
                        onClick = onCloseSettings,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = stringResource(R.string.settings_done),
                        testTag = "personalization_done_button",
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

        HomeSectionEditorSheet(
            visible = showHomeSectionEditor,
            sectionOrder = homeSectionOrder,
            hiddenSections = hiddenHomeSections,
            onToggleSection = onToggleHomeSection,
            onReorderSections = onSetHomeSectionOrder,
            onResetToDefault = onResetHomeSectionsToDefault,
            onDismiss = { showHomeSectionEditor = false },
        )

        BottomBarTabEditorSheet(
            visible = showBottomBarEditor,
            pinnedTabs = pinnedBottomBarTabs,
            onToggleTab = onTogglePinnedBottomBarTab,
            onSetPinnedTabs = onSetPinnedBottomBarTabs,
            onResetToDefault = onResetPinnedBottomBarTabs,
            onDismiss = { showBottomBarEditor = false },
        )
    }
}

@Composable
internal fun TrackSwipeGesturesSettingsSection(
    swipeRightAction: TrackSwipeAction,
    swipeLeftAction: TrackSwipeAction,
    onSelectSwipeRightAction: (TrackSwipeAction) -> Unit,
    onSelectSwipeLeftAction: (TrackSwipeAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_swipe_section_header),
        footer = stringResource(R.string.settings_personalization_swipe_section_footer),
        modifier = modifier,
    ) {
        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.settings_personalization_swipe_right),
            options = TrackSwipeAction.entries,
            current = swipeRightAction,
            label = { action -> context.getString(TrackSwipeActionMath.resolveActionLabelRes(action)) },
            onSelect = { next ->
                DebugEventRecorder.log("SETTINGS", "SwipeRightAction -> ${next.wireKey}")
                onSelectSwipeRightAction(next)
            },
            rowTestTag = "settings_swipe_right_action",
            triggerTestTag = "settings_swipe_right_action_trigger",
            optionTestTag = { "settings_swipe_right_action_${it.wireKey}" },
            anchorId = "settings_swipe_right_action",
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.settings_personalization_swipe_left),
            options = TrackSwipeAction.entries,
            current = swipeLeftAction,
            label = { action -> context.getString(TrackSwipeActionMath.resolveActionLabelRes(action)) },
            onSelect = { next ->
                DebugEventRecorder.log("SETTINGS", "SwipeLeftAction -> ${next.wireKey}")
                onSelectSwipeLeftAction(next)
            },
            rowTestTag = "settings_swipe_left_action",
            triggerTestTag = "settings_swipe_left_action_trigger",
            optionTestTag = { "settings_swipe_left_action_${it.wireKey}" },
            anchorId = "settings_swipe_left_action",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
internal fun HomeScreenSettingsSection(
    enabledCount: Int,
    totalCount: Int,
    onOpenHomeSectionEditor: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_home_section_header),
        footer = stringResource(R.string.settings_personalization_home_section_footer),
        modifier = modifier,
    ) {
        SettingsNavigationRow(
            title = stringResource(R.string.settings_personalization_home_customize_row),
            titleColor = colors.labelPrimary,
            trailingText = stringResource(R.string.home_editor_enabled_count, enabledCount, totalCount),
            testTag = "settings_personalization_home_sections_row",
            onClick = {
                DebugEventRecorder.log("SETTINGS", "Open HomeSectionEditorSheet")
                onOpenHomeSectionEditor()
            },
        )
    }
}

@Composable
internal fun BottomBarSettingsSection(
    pinnedCount: Int,
    maxExtraCount: Int,
    onOpenBottomBarEditor: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_bottom_bar_header),
        footer = stringResource(R.string.settings_personalization_bottom_bar_footer),
        modifier = modifier,
    ) {
        SettingsNavigationRow(
            title = stringResource(R.string.settings_personalization_bottom_bar_row),
            titleColor = colors.labelPrimary,
            trailingText = stringResource(R.string.bottom_bar_editor_pinned_count, pinnedCount, maxExtraCount),
            testTag = "settings_personalization_bottom_bar_row",
            onClick = {
                DebugEventRecorder.log("SETTINGS", "Open BottomBarTabEditorSheet")
                onOpenBottomBarEditor()
            },
        )
    }
}

@Composable
internal fun CloudPlayQueueSettingsSection(
    cloudQueueSyncEnabled: Boolean,
    cloudQueueAutoResumeEnabled: Boolean,
    onSetCloudQueueSyncEnabled: (Boolean) -> Unit,
    onSetCloudQueueAutoResumeEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_cloud_queue_header),
        footer = stringResource(R.string.settings_personalization_cloud_queue_footer),
        modifier = modifier,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_cloud_queue_sync_title),
            subtitle = stringResource(R.string.settings_cloud_queue_sync_subtitle),
            checked = cloudQueueSyncEnabled,
            testTag = "settings_cloud_queue_sync_switch",
            onCheckedChange = { enabled ->
                DebugEventRecorder.log("SETTINGS", "CloudQueueSyncEnabled -> $enabled")
                onSetCloudQueueSyncEnabled(enabled)
            },
        )
        if (cloudQueueSyncEnabled) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_cloud_queue_auto_resume_title),
                subtitle = stringResource(R.string.settings_cloud_queue_auto_resume_subtitle),
                checked = cloudQueueAutoResumeEnabled,
                testTag = "settings_cloud_queue_auto_resume_switch",
                onCheckedChange = { enabled ->
                    DebugEventRecorder.log("SETTINGS", "CloudQueueAutoResumeEnabled -> $enabled")
                    onSetCloudQueueAutoResumeEnabled(enabled)
                },
            )
        }
    }
}

@Composable
internal fun PredictiveBackSettingsSection(
    predictiveBackEnabled: Boolean,
    onSetPredictiveBackEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_navigation_header),
        footer = stringResource(R.string.settings_personalization_navigation_footer),
        modifier = modifier,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_predictive_back_title),
            subtitle = stringResource(R.string.settings_predictive_back_subtitle),
            checked = predictiveBackEnabled,
            testTag = "settings_predictive_back_switch",
            automationTargetId = "settings.gestures.predictive_back",
            onCheckedChange = { enabled ->
                DebugEventRecorder.log("SETTINGS", "PredictiveBackEnabled -> $enabled")
                onSetPredictiveBackEnabled(enabled)
            },
        )
    }
}
