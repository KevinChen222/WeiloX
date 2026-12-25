package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.ui.ListenNowSectionIds
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.list.mochiReorderable
import ui.feice.mochi.list.rememberMochiReorderState
import ui.feice.mochi.shape.MochiContinuity
import ui.feice.mochi.shape.MochiRoundedRectangle

private val HomeEditorCardCorner = 16.dp
private val HomeEditorRowHeight = 52.dp

@Immutable
internal data class PluginHomeSectionItem(
    val id: String,
    val title: String,
)

private fun <T> reorderSectionItems(
    order: List<T>,
    fromIndex: Int,
    toIndex: Int,
): List<T>? {
    if (order.size <= 1) return null
    if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) return null
    val mutable = order.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable
}

/**
 * Pure JVM helper for reordering [order] when dragging a Home section from [fromIndex] to [toIndex].
 * Returns `null` when indices are out of bounds or identical.
 */
internal fun reorderHomeSections(
    order: List<HomeSectionKey>,
    fromIndex: Int,
    toIndex: Int,
): List<HomeSectionKey>? = reorderSectionItems(order, fromIndex, toIndex)

/**
 * Pure JVM helper for reordering plugin Home sections when dragging from [fromIndex] to [toIndex].
 */
internal fun reorderPluginHomeSections(
    order: List<PluginHomeSectionItem>,
    fromIndex: Int,
    toIndex: Int,
): List<PluginHomeSectionItem>? = reorderSectionItems(order, fromIndex, toIndex)

/**
 * Pure JVM helper applying a persisted [savedOrder] to the plugin's currently available
 * [defaultItems], preserving saved positions for known IDs, skipping removed IDs, and appending
 * newly added sections in their default order.
 */
internal fun orderPluginHomeSectionItems(
    defaultItems: List<PluginHomeSectionItem>,
    savedOrder: List<String>,
): ImmutableList<PluginHomeSectionItem> {
    if (defaultItems.size <= 1 || savedOrder.isEmpty()) return defaultItems.toImmutableList()
    val byId = LinkedHashMap<String, PluginHomeSectionItem>(defaultItems.size)
    for (item in defaultItems) {
        byId.putIfAbsent(item.id, item)
    }
    val ordered = ArrayList<PluginHomeSectionItem>(defaultItems.size)
    val seen = HashSet<String>(defaultItems.size)
    for (rawId in savedOrder) {
        val id = rawId.trim()
        val match = byId[id]
        if (match != null && seen.add(id)) {
            ordered.add(match)
        }
    }
    for (item in defaultItems) {
        if (seen.add(item.id)) {
            ordered.add(item)
        }
    }
    return ordered.toImmutableList()
}

/**
 * Mochi bottom sheet allowing users to toggle each of the 11 Home screen shelves ON/OFF,
 * drag-to-reorder them at 120Hz (matching Library category editing aesthetics), or reset to defaults.
 */
@Composable
internal fun HomeSectionEditorSheet(
    visible: Boolean,
    sectionOrder: ImmutableList<HomeSectionKey>,
    hiddenSections: ImmutableSet<HomeSectionKey>,
    onToggleSection: (HomeSectionKey) -> Unit,
    onReorderSections: (List<HomeSectionKey>) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val normalizedOrder = remember(sectionOrder) { HomeSectionKey.normalizeOrder(sectionOrder) }
    var workingOrder by remember { mutableStateOf(normalizedOrder.toList()) }
    var pendingCommittedOrder by remember { mutableStateOf<List<HomeSectionKey>?>(null) }

    LaunchedEffect(normalizedOrder, visible) {
        if (pendingCommittedOrder != null && normalizedOrder == pendingCommittedOrder) {
            pendingCommittedOrder = null
        }
        if (pendingCommittedOrder == null) {
            workingOrder = normalizedOrder.toList()
        }
    }

    val currentOnReorder by rememberUpdatedState(onReorderSections)
    val reorderState = rememberMochiReorderState { from, to ->
        val updated = reorderHomeSections(workingOrder, from, to) ?: return@rememberMochiReorderState
        workingOrder = updated
        pendingCommittedOrder = updated
        currentOnReorder(updated)
    }

    val isDefault = remember(workingOrder, hiddenSections) {
        workingOrder == HomeSectionKey.DefaultOrder && hiddenSections == HomeSectionKey.DefaultHidden
    }
    val cardListColors = rememberHomeEditorCardListColors()
    val draggedRowContainerColor = if (colors.isDark) colors.surfaceElevated else colors.bgGroupedPrimary
    val checkboxColors = remember(colors.brandPrimary, colors.onBrandPrimary, colors.labelTertiary) {
        MochiCheckboxColors(
            checked = colors.brandPrimary,
            checkmark = colors.onBrandPrimary,
            ring = colors.labelTertiary,
        )
    }
    val hoistedReorderIcon = WeiloMochiIcons.reorderThree()
    val overscroll = rememberMochiOverscrollEffect()
    val listState = rememberLazyListState()
    if (visible) {
        RegisterAutomationOverlay("home.section_editor.sheet", "*", onDismiss, listOf("home.section_editor."))
        RegisterAutomationScrollContainer(containerId = "home.section_editor.sheet", listState = listState)
    }

    WeiloMochiSheet(
        visible = visible, onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large), initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.home_editor_title),
        modifier = modifier.automationTarget("home.section_editor.sheet", AutomationTargetType.DIALOG, interactive = false).testTag("home_section_editor_sheet"),
    ) {
        LazyColumn(
            state = listState, userScrollEnabled = !reorderState.isDragging,
            overscrollEffect = if (reorderState.isDragging) null else overscroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().testTag("home_section_editor_list"),
        ) {
            item(key = "home_editor_subtitle") {
                Text(
                    text = stringResource(R.string.home_editor_subtitle),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "home_editor_reorder_card") {
                WeiloMochiListCard(
                    modifier = Modifier.fillMaxWidth(),
                    showDividers = !reorderState.isDragging,
                    animateHeight = false,
                    colors = cardListColors,
                ) {
                    workingOrder.forEachIndexed { index, sectionKey ->
                        key("home_sec_${sectionKey.wireKey}") {
                            val isEnabled = sectionKey !in hiddenSections
                            val isDraggingThis = reorderState.draggingKey == sectionKey
                            val rowDividerModifier = remember {
                                Modifier.mochiListDivider(56.dp)
                            }
                            val rowShape = remember(index, workingOrder.size) {
                                homeEditorRowShape(index, workingOrder.size)
                            }
                            HomeSectionEditorRow(
                                label = stringResource(sectionKey.labelRes),
                                rowTag = "home_editor_row_${sectionKey.wireKey}",
                                dragTag = "home_editor_drag_${sectionKey.wireKey}",
                                icon = sectionKey.vectorIcon(),
                                reorderIcon = hoistedReorderIcon,
                                isEnabled = isEnabled,
                                isDragging = isDraggingThis,
                                showCheckbox = true,
                                checkboxColors = checkboxColors,
                                rowShape = rowShape,
                                modifier = rowDividerModifier.mochiReorderable(
                                    state = reorderState,
                                    key = sectionKey,
                                    index = index,
                                    liftedColor = draggedRowContainerColor,
                                    enabled = true,
                                ),
                                onToggle = {
                                    if (!reorderState.isDragging) {
                                        haptics.tick()
                                        onToggleSection(sectionKey)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item(key = "home_editor_reset_action") {
                HomeEditorResetButton(
                    isDefault = isDefault,
                    onReset = {
                        haptics.tick()
                        workingOrder = HomeSectionKey.DefaultOrder.toList()
                        pendingCommittedOrder = null
                        onResetToDefault()
                    },
                )
            }
        }
    }
}

/**
 * Mochi bottom sheet allowing users to drag-to-reorder the Home sections provided by the active
 * plugin audio source at 120Hz, sharing the exact same visual chrome and physics as server mode.
 */
@Composable
internal fun PluginHomeSectionEditorSheet(
    visible: Boolean,
    sourceKey: String,
    defaultSections: ImmutableList<PluginHomeSectionItem>,
    savedOrder: ImmutableList<String>,
    onReorderSections: (List<String>) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val resolvedOrder = remember(defaultSections, savedOrder) {
        orderPluginHomeSectionItems(defaultSections, savedOrder)
    }
    var workingOrder by remember(sourceKey) { mutableStateOf(resolvedOrder.toList()) }
    var pendingCommittedIds by remember(sourceKey) { mutableStateOf<List<String>?>(null) }

    LaunchedEffect(sourceKey, resolvedOrder, visible) {
        val resolvedIds = resolvedOrder.map { it.id }
        if (pendingCommittedIds != null && resolvedIds == pendingCommittedIds) {
            pendingCommittedIds = null
        }
        if (pendingCommittedIds == null) {
            workingOrder = resolvedOrder.toList()
        }
    }

    val currentOnReorder by rememberUpdatedState(onReorderSections)
    val reorderState = rememberMochiReorderState { from, to ->
        val updated = reorderPluginHomeSections(workingOrder, from, to) ?: return@rememberMochiReorderState
        val updatedIds = updated.map { it.id }
        workingOrder = updated
        pendingCommittedIds = updatedIds
        currentOnReorder(updatedIds)
    }

    val defaultIds = remember(defaultSections) { defaultSections.map { it.id } }
    val isDefault = remember(workingOrder, defaultIds) {
        workingOrder.map { it.id } == defaultIds
    }
    val cardListColors = rememberHomeEditorCardListColors()
    val draggedRowContainerColor = if (colors.isDark) colors.surfaceElevated else colors.bgGroupedPrimary
    val hoistedReorderIcon = WeiloMochiIcons.reorderThree()
    val overscroll = rememberMochiOverscrollEffect()
    val listState = rememberLazyListState()
    if (visible) {
        RegisterAutomationOverlay("home.section_editor.sheet", "*", onDismiss, listOf("home.section_editor."))
        RegisterAutomationScrollContainer(containerId = "home.section_editor.sheet", listState = listState)
    }

    WeiloMochiSheet(
        visible = visible, onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large), initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.home_editor_title),
        modifier = modifier.automationTarget("home.section_editor.sheet", AutomationTargetType.DIALOG, interactive = false).testTag("home_section_editor_sheet"),
    ) {
        LazyColumn(
            state = listState, userScrollEnabled = !reorderState.isDragging,
            overscrollEffect = if (reorderState.isDragging) null else overscroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().testTag("home_section_editor_list"),
        ) {
            item(key = "home_editor_subtitle") {
                Text(
                    text = stringResource(R.string.home_editor_plugin_subtitle),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            if (workingOrder.isNotEmpty()) {
                item(key = "home_editor_reorder_card") {
                    WeiloMochiListCard(
                        modifier = Modifier.fillMaxWidth(),
                        showDividers = !reorderState.isDragging,
                        animateHeight = false,
                        colors = cardListColors,
                    ) {
                        workingOrder.forEachIndexed { index, item ->
                            key("plugin_home_sec_${item.id}") {
                                val isDraggingThis = reorderState.draggingKey == item.id
                                val rowDividerModifier = remember {
                                    Modifier.mochiListDivider(54.dp)
                                }
                                val rowShape = remember(index, workingOrder.size) {
                                    homeEditorRowShape(index, workingOrder.size)
                                }
                                HomeSectionEditorRow(
                                    label = item.title,
                                    rowTag = "home_editor_row_${item.id}",
                                    dragTag = "home_editor_drag_${item.id}",
                                    icon = item.vectorIcon(),
                                    reorderIcon = hoistedReorderIcon,
                                    isEnabled = true,
                                    isDragging = isDraggingThis,
                                    showCheckbox = false,
                                    checkboxColors = null,
                                    rowShape = rowShape,
                                    modifier = rowDividerModifier.mochiReorderable(
                                        state = reorderState,
                                        key = item.id,
                                        index = index,
                                        liftedColor = draggedRowContainerColor,
                                        enabled = workingOrder.size > 1,
                                    ),
                                    onToggle = null,
                                )
                            }
                        }
                    }
                }
            }

            item(key = "home_editor_reset_action") {
                HomeEditorResetButton(
                    isDefault = isDefault,
                    onReset = {
                        haptics.tick()
                        workingOrder = defaultSections.toList()
                        pendingCommittedIds = null
                        onResetToDefault()
                    },
                )
            }
        }
    }
}

@Composable
private fun rememberHomeEditorCardListColors(): MochiListColors {
    val colors = AmTheme.colors
    val listColors = weiloMochiListColors()
    val cardContainerColor = if (colors.isDark) listColors.container else colors.surfaceCard
    return remember(listColors, cardContainerColor) {
        if (listColors.container == cardContainerColor) {
            listColors
        } else {
            MochiListColors(
                container = cardContainerColor,
                content = listColors.content,
                secondary = listColors.secondary,
                divider = listColors.divider,
                highlight = listColors.highlight,
                accent = listColors.accent,
                destructive = listColors.destructive,
                chevron = listColors.chevron,
            )
        }
    }
}

private fun homeEditorRowShape(index: Int, size: Int): Shape = when {
    size == 1 -> AmHardwareShapes.SettingsSectionCard
    index == 0 -> ContinuousRoundedRectangle(
        topStart = HomeEditorCardCorner,
        topEnd = HomeEditorCardCorner,
        bottomEnd = 0.dp,
        bottomStart = 0.dp,
        continuity = MochiContinuity,
    )
    index == size - 1 -> ContinuousRoundedRectangle(
        topStart = 0.dp,
        topEnd = 0.dp,
        bottomEnd = HomeEditorCardCorner,
        bottomStart = HomeEditorCardCorner,
        continuity = MochiContinuity,
    )
    else -> RectangleShape
}

@Composable
private fun HomeEditorResetButton(
    isDefault: Boolean,
    onReset: () -> Unit,
) {
    val colors = AmTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WeiloMochiButton(
            onClick = onReset, enabled = !isDefault, style = MochiButtonStyle.Tonal,
            modifier = Modifier.fillMaxWidth().automationTarget("home.section_editor.reset", AutomationTargetType.BUTTON, enabled = !isDefault, onClick = onReset).testTag("home_section_editor_reset"),
        ) {
            Text(
                text = stringResource(R.string.home_editor_reset),
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = if (isDefault) colors.labelTertiary else colors.brandText,
            )
        }
    }
}

@Composable
private fun HomeSectionEditorRow(
    label: String,
    rowTag: String,
    dragTag: String,
    icon: ImageVector,
    reorderIcon: ImageVector,
    isEnabled: Boolean,
    isDragging: Boolean,
    showCheckbox: Boolean,
    checkboxColors: MochiCheckboxColors?,
    rowShape: Shape,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val dragShape: Shape = remember { MochiRoundedRectangle(12.dp) }
    val activeShape = if (isDragging) dragShape else rowShape
    val clickModifier = if (onToggle != null) {
        Modifier
            .weiloTrackRowPressFeedback(
                shape = activeShape,
                interactionSource = interactionSource,
                enabled = !isDragging,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onToggle,
            )
    } else {
        Modifier
    }

    Row(
        modifier = modifier.fillMaxWidth().height(HomeEditorRowHeight).clip(activeShape).then(clickModifier)
            .automationTarget(
                id = "home.section_editor.row", type = if (showCheckbox) AutomationTargetType.SWITCH else AutomationTargetType.BUTTON,
                label = label, entryId = rowTag.removePrefix("home_editor_row_"), checked = if (showCheckbox) isEnabled else null, onClick = onToggle,
            )
            .testTag(rowTag).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showCheckbox && checkboxColors != null) {
            MochiCheckbox(
                checked = isEnabled,
                onCheckedChange = null,
                colors = checkboxColors,
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(
                    if (isEnabled) colors.brandPrimary else colors.labelTertiary,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = AmTheme.typography.body,
            color = if (isEnabled) colors.labelPrimary else colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = HomeEditorRowHeight)
                .testTag(dragTag),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Image(
                painter = rememberVectorPainter(reorderIcon),
                contentDescription = stringResource(R.string.home_editor_drag_a11y),
                colorFilter = ColorFilter.tint(
                    if (isDragging) colors.brandPrimary else colors.labelTertiary,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PluginHomeSectionItem.vectorIcon(): ImageVector = when (id) {
    ListenNowSectionIds.RECENT -> WeiloMochiIcons.musicalNote(selected = false)
    ListenNowSectionIds.NEWEST -> WeiloMochiIcons.albums(selected = false)
    ListenNowSectionIds.FREQUENT -> WeiloMochiIcons.heart(selected = false)
    ListenNowSectionIds.STARRED -> WeiloMochiIcons.star(selected = false)
    ListenNowSectionIds.RANDOM -> WeiloMochiIcons.refresh()
    "plugin_daily_playlists" -> WeiloMochiIcons.listView(selected = false)
    "plugin_recommend_podcasts" -> WeiloMochiIcons.musicalNotes(selected = true)
    else -> WeiloMochiIcons.listView(selected = false)
}

@Composable
private fun HomeSectionKey.vectorIcon(): ImageVector = when (this) {
    HomeSectionKey.RECENT -> WeiloMochiIcons.musicalNote(selected = false)
    HomeSectionKey.NEWEST -> WeiloMochiIcons.albums(selected = false)
    HomeSectionKey.FREQUENT -> WeiloMochiIcons.heart(selected = false)
    HomeSectionKey.STARRED_ALBUMS -> WeiloMochiIcons.star(selected = false)
    HomeSectionKey.RANDOM_ALBUMS -> WeiloMochiIcons.refresh()
    HomeSectionKey.RANDOM_SONGS -> WeiloMochiIcons.musicalNotes(selected = false)
    HomeSectionKey.RANDOM_ARTISTS -> WeiloMochiIcons.people(selected = false)
    HomeSectionKey.ARTIST_RADIO -> WeiloMochiIcons.musicalNotes(selected = true)
    HomeSectionKey.PLAYLISTS -> WeiloMochiIcons.listView(selected = false)
    HomeSectionKey.GENRES -> WeiloMochiIcons.folder(selected = false)
    HomeSectionKey.STARRED_SONGS -> WeiloMochiIcons.star(selected = true)
}
