package com.amplayer.navidrome.ui.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.common.pluginSectionIcon
import com.amplayer.navidrome.ui.common.podcast
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.libraryCategoryKeyToSubPage
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedSource
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import ui.feice.mochi.basic.MochiBadge
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiReorderState
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.list.mochiReorderable
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import ui.feice.mochi.shape.MochiContinuity
import ui.feice.mochi.shape.MochiRoundedRectangle

@Composable
internal fun LibraryCategoryReorderCard(
    displayedCategories: List<LibraryCategoryKey>,
    hiddenCategories: ImmutableSet<LibraryCategoryKey>,
    editMode: Boolean,
    offlineMode: Boolean,
    reorderState: MochiReorderState,
    hoistedReorderIcon: ImageVector,
    hoistedChevronForward: ImageVector,
    counts: LibraryCountsState?,
    overview: LibraryOverviewState,
    realAlbumCount: Int,
    downloadedCount: Int,
    activeServer: ServerConfig,
    scopedPluginLibrary: PluginLibraryState?,
    onToggleCategoryVisible: (LibraryCategoryKey) -> Unit,
    onOpenDownloads: (() -> Unit)?,
    onOpenCategory: (LibraryCategoryKey) -> Unit,
    onHapticTick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val listColors = weiloMochiListColors()
    val cardContainerColor = if (colors.isDark) listColors.container else colors.bgGroupedPrimary
    val cardListColors = remember(listColors, cardContainerColor) {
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
    val draggedRowContainerColor = if (colors.isDark) colors.surfaceElevated else colors.surfaceCard
    val visibleCategoryCount = remember(displayedCategories, hiddenCategories) {
        displayedCategories.count { it !in hiddenCategories }
    }
    val editControlSpring = rememberScaledMochiSpring(AmMotion.Control)
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val parentRoute = LocalMochiCardExpandParentRoute.current
    val baseTitle3Style = AmTheme.typography.title3
    val categoryLabelStyle = remember(baseTitle3Style) {
        baseTitle3Style.copy(
            fontSize = 19.sp,
            fontWeight = FontWeight.Normal,
        )
    }
    val editProgressState = animateFloatAsState(
        targetValue = if (editMode) 1f else 0f,
        animationSpec = editControlSpring,
        label = "library_category_edit_progress",
    )
    val dividerInset = resolveLibraryCategoryDividerInsetMatrix(editMode)
    val categoryCheckColors = remember(colors.brandPrimary, colors.onBrandPrimary, colors.labelTertiary) {
        MochiCheckboxColors(
            checked = colors.brandPrimary,
            checkmark = colors.onBrandPrimary,
            ring = colors.labelTertiary,
        )
    }

    WeiloMochiListCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        showDividers = !reorderState.isDragging,
        animateHeight = false,
        colors = cardListColors,
    ) {
        displayedCategories.forEachIndexed { index, category ->
            key("cat_${category.name}") {
                // 每行持有独立的 ListItemInfo，避免 MochiListCard 在布局阶段跨行互相覆写边距/圆角标记
                val rowDividerModifier = remember(dividerInset) {
                    Modifier.mochiListDivider(dividerInset)
                }
                val isVisible = category !in hiddenCategories
                val canToggleVisibility = !isVisible || visibleCategoryCount > 1
                val isDraggingThis = editMode && reorderState.draggingKey == category
                val rowShape: Shape = remember(index, displayedCategories.size) {
                    when {
                        displayedCategories.size == 1 -> AmHardwareShapes.SettingsSectionCard
                        index == 0 -> ContinuousRoundedRectangle(
                            topStart = LibraryCategoryCardCorner,
                            topEnd = LibraryCategoryCardCorner,
                            bottomEnd = 0.dp,
                            bottomStart = 0.dp,
                            continuity = MochiContinuity,
                        )
                        index == displayedCategories.lastIndex -> ContinuousRoundedRectangle(
                            topStart = 0.dp,
                            topEnd = 0.dp,
                            bottomEnd = LibraryCategoryCardCorner,
                            bottomStart = LibraryCategoryCardCorner,
                            continuity = MochiContinuity,
                        )
                        else -> RectangleShape
                    }
                }
                val rowLabel = when {
                    category == LibraryCategoryKey.DOWNLOADS && offlineMode ->
                        stringResource(R.string.bm_library_downloads_offline)
                    category == LibraryCategoryKey.STARRED -> stringResource(R.string.favorites_title)
                    else -> stringResource(category.labelRes)
                }
                val countLabel = resolveLibraryCategoryCountLabelMatrix(
                    category = category,
                    counts = counts,
                    overview = overview,
                    realAlbumCount = realAlbumCount,
                    downloadedCount = downloadedCount,
                    activeServer = activeServer,
                    pluginLibrary = scopedPluginLibrary,
                )
                val subPage = libraryCategoryKeyToSubPage(category)
                val expandKey: MochiCardExpandKey? = when {
                    editMode -> null
                    category == LibraryCategoryKey.DOWNLOADS -> MochiCardExpandKey.Downloads
                    subPage != null -> MochiCardExpandKey.LibraryCategory(subPage)
                    else -> null
                }
                val rowSourceId = "library_cat_${category.name}"
                val rowIcon = category.vectorIcon()
                val rowExpandCorner = if (
                    displayedCategories.size == 1 ||
                    index == 0 ||
                    index == displayedCategories.lastIndex
                ) {
                    LibraryCategoryCardCorner
                } else {
                    16.dp
                }
                val rowClick: () -> Unit = {
                    if (!reorderState.isDragging) {
                        if (editMode) {
                            if (canToggleVisibility) { onHapticTick(); onToggleCategoryVisible(category) }
                        } else {
                            onHapticTick()
                            if (expandKey != null) mochiCardRegistry?.selectSourceForNextTransition(key = expandKey, parentRoute = parentRoute, sourceId = rowSourceId)
                            if (category == LibraryCategoryKey.DOWNLOADS) onOpenDownloads?.invoke() else onOpenCategory(category)
                        }
                    }
                }
                val rowTargetId = when (category) {
                    LibraryCategoryKey.PLAYLISTS -> "library.row.playlists"
                    LibraryCategoryKey.ALBUMS -> "library.row.albums"
                    LibraryCategoryKey.ARTISTS -> "library.row.artists"
                    LibraryCategoryKey.SONGS -> "library.row.songs"
                    LibraryCategoryKey.GENRES -> "library.row.genres"
                    LibraryCategoryKey.STARRED -> "library.row.starred"
                    LibraryCategoryKey.DOWNLOADS -> "library.row.downloads"
                    LibraryCategoryKey.MUSIC_FOLDERS -> "library.row.folders"
                    LibraryCategoryKey.PODCASTS -> "library.row.podcasts"
                }
                LibraryCategoryRow(
                    icon = rowIcon, reorderIcon = hoistedReorderIcon, chevronIcon = hoistedChevronForward,
                    label = rowLabel, labelStyle = categoryLabelStyle, countLabel = countLabel,
                    showCountAsBadge = category == LibraryCategoryKey.DOWNLOADS, editMode = editMode,
                    editProgress = { editProgressState.value }, isVisible = isVisible,
                    canToggleVisibility = canToggleVisibility, checkColors = categoryCheckColors,
                    rowShape = rowShape, isDragging = isDraggingThis, expandKey = expandKey, expandSourceId = rowSourceId,
                    testTag = "library_cat_${category.name.lowercase()}",
                    dragHandleTestTag = "library_cat_drag_${category.name.lowercase()}",
                    modifier = rowDividerModifier
                        .automationTarget(rowTargetId, AutomationTargetType.BUTTON, label = rowLabel, checked = if (editMode) isVisible else null, value = countLabel, onClick = rowClick)
                        .mochiReorderable(state = reorderState, key = category, index = index, liftedColor = draggedRowContainerColor, enabled = editMode)
                        .mochiCardExpandSource(key = expandKey, sourceId = rowSourceId, cornerRadius = rowExpandCorner, containerColor = cardContainerColor),
                    onClick = rowClick,
                )
            }
        }
    }
}

@Composable
internal fun PluginCustomLibrarySectionsCard(
    pluginCustomSections: ImmutableList<PluginLibrarySectionSpec>,
    scopedPluginLibrary: PluginLibraryState?,
    hoistedChevronForward: ImageVector,
    onOpenCustomLibrarySection: (PluginLibrarySectionSpec) -> Unit,
    onHapticTick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val listColors = weiloMochiListColors()
    val cardContainerColor = if (colors.isDark) listColors.container else colors.bgGroupedPrimary
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val parentRoute = LocalMochiCardExpandParentRoute.current
    val baseTitle3Style = AmTheme.typography.title3
    val sectionTitleStyle = remember(baseTitle3Style) {
        baseTitle3Style.copy(
            fontSize = 18.sp,
            fontWeight = FontWeight.Normal,
        )
    }
    val cardListColors = remember(listColors, cardContainerColor) {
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
    WeiloMochiListCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 12.dp, bottom = 4.dp)
            .testTag("plugin_custom_sections_card"),
        showDividers = true,
        animateHeight = false,
        colors = cardListColors,
    ) {
        pluginCustomSections.forEachIndexed { index, section ->
            key("custom_sec_${section.id}") {
                val rowDividerModifier = remember {
                    Modifier.mochiListDivider(56.dp)
                }
                val rowShape: Shape = remember(index, pluginCustomSections.size) {
                    when {
                        pluginCustomSections.size == 1 -> AmHardwareShapes.SettingsSectionCard
                        index == 0 -> ContinuousRoundedRectangle(
                            topStart = LibraryCategoryCardCorner,
                            topEnd = LibraryCategoryCardCorner,
                            bottomEnd = 0.dp,
                            bottomStart = 0.dp,
                            continuity = MochiContinuity,
                        )
                        index == pluginCustomSections.lastIndex -> ContinuousRoundedRectangle(
                            topStart = 0.dp,
                            topEnd = 0.dp,
                            bottomEnd = LibraryCategoryCardCorner,
                            bottomStart = LibraryCategoryCardCorner,
                            continuity = MochiContinuity,
                        )
                        else -> RectangleShape
                    }
                }
                val cachedCount = scopedPluginLibrary?.customSections?.get(section.id)
                    ?.displayCountFor(section.itemType) ?: 0
                val sectionCountLabel = cachedCount.takeIf { it > 0 }?.toString().orEmpty()
                val sectionIcon = WeiloMochiIcons.pluginSectionIcon(section.safeIcon, selected = false)
                val expandKey = MochiCardExpandKey.LibraryCategory(LibrarySubPage.CUSTOM_SECTION(section.id))
                val sectionSourceId = "library_custom_section_${section.id}"
                val rowExpandCorner = if (
                    pluginCustomSections.size == 1 ||
                    index == 0 ||
                    index == pluginCustomSections.lastIndex
                ) {
                    LibraryCategoryCardCorner
                } else {
                    16.dp
                }
                val sectionClick = {
                    onHapticTick()
                    mochiCardRegistry?.selectSourceForNextTransition(
                        key = expandKey,
                        parentRoute = parentRoute,
                        sourceId = sectionSourceId,
                    )
                    onOpenCustomLibrarySection(section)
                }
                PluginCustomLibrarySectionRow(
                    icon = sectionIcon,
                    chevronIcon = hoistedChevronForward,
                    title = section.title,
                    titleStyle = sectionTitleStyle,
                    subtitle = section.subtitle,
                    countLabel = sectionCountLabel,
                    rowShape = rowShape,
                    expandKey = expandKey,
                    expandSourceId = sectionSourceId,
                    testTag = "library_custom_section_${section.id}",
                    modifier = rowDividerModifier
                        .automationTarget(
                            "plugin.library.section", AutomationTargetType.BUTTON, label = section.title, dataId = section.id, entryId = section.id, onClick = sectionClick,
                        )
                        .mochiCardExpandSource(key = expandKey, sourceId = sectionSourceId, cornerRadius = rowExpandCorner, containerColor = cardContainerColor),
                    onClick = sectionClick,
                )
            }
        }
    }
}

@Composable
private fun LibraryCategoryRow(
    icon: ImageVector,
    reorderIcon: ImageVector,
    chevronIcon: ImageVector,
    label: String,
    labelStyle: androidx.compose.ui.text.TextStyle,
    countLabel: String,
    showCountAsBadge: Boolean,
    editMode: Boolean,
    editProgress: () -> Float,
    isVisible: Boolean,
    canToggleVisibility: Boolean,
    checkColors: MochiCheckboxColors,
    rowShape: Shape,
    expandKey: MochiCardExpandKey?,
    expandSourceId: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    dragHandleTestTag: String? = null,
) {
    val colors = AmTheme.colors
    val rowInteractionSource = remember { MutableInteractionSource() }
    val showEditSlots by remember(editMode) {
        derivedStateOf { editMode || editProgress() > 0.001f }
    }
    val bounceSpring = rememberScaledMochiSpring(AmMotion.Bounce)
    val checkBounceScale = remember { Animatable(1f) }
    var previousVisible by remember { mutableStateOf(isVisible) }
    LaunchedEffect(isVisible, editMode) {
        if (editMode && isVisible && !previousVisible) {
            checkBounceScale.snapTo(0.84f)
            checkBounceScale.animateTo(1f, bounceSpring)
        }
        previousVisible = isVisible
    }

    val dragShape: Shape = remember { MochiRoundedRectangle(12.dp) }
    val activeShape = if (isDragging) dragShape else rowShape
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(AmTheme.spacing.libraryCategoryRowHeight)
            .clip(activeShape)
            .weiloTrackRowPressFeedback(
                shape = activeShape,
                interactionSource = rowInteractionSource,
                enabled = !isDragging,
            )
            .testTag(testTag)
            .clickable(
                interactionSource = rowInteractionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showEditSlots) {
            Box(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val progress = editProgress().coerceIn(0f, 1f)
                        val w = (LibraryEditCheckSlotWidth.toPx() * progress).roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0))
                        val h = placeable.height.coerceAtLeast(constraints.minHeight)
                        layout(w, h) {
                            placeable.place(0, (h - placeable.height) / 2)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                MochiCheckbox(
                    checked = isVisible,
                    onCheckedChange = null,
                    enabled = canToggleVisibility,
                    colors = checkColors,
                    modifier = Modifier.graphicsLayer {
                        val p = editProgress().coerceIn(0f, 1f)
                        val s = checkBounceScale.value * (0.85f + 0.15f * p)
                        alpha = p
                        scaleX = s
                        scaleY = s
                    },
                )
            }
        }

        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f)) {
            val sharedTitleKey = if (expandKey == MochiCardExpandKey.Downloads && label != stringResource(R.string.library_category_downloads)) null else expandKey
            Text(
                text = label,
                style = labelStyle,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.mochiCardExpandSharedSource(sharedTitleKey, expandSourceId, MochiCardExpandSharedSlot.TITLE),
            )
        }
        if (showCountAsBadge) {
            val badgeText = if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
                countLabel
            } else {
                null
            }
            MochiBadge(
                text = badgeText,
                color = colors.brandPrimary,
                contentColor = colors.onBrandPrimary,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .testTag("${testTag}_badge"),
            )
        } else if (!editMode && countLabel.isNotEmpty() && countLabel != "0") {
            Text(
                text = countLabel,
                style = AmTheme.typography.subhead.tabularNumbers,
                color = colors.labelSecondary,
                modifier = Modifier.graphicsLayer {
                    alpha = (1f - editProgress()).coerceIn(0f, 1f)
                },
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (showEditSlots) {
            Box(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val progress = editProgress().coerceIn(0f, 1f)
                        val w = (LibraryEditDragHandleWidth.toPx() * progress).roundToInt().coerceAtLeast(0)
                        val placeable = measurable.measure(
                            constraints.copy(
                                minWidth = 0,
                                maxWidth = LibraryEditDragHandleWidth.roundToPx().coerceAtLeast(1),
                            ),
                        )
                        val h = placeable.height.coerceAtLeast(constraints.minHeight)
                        layout(w, h) {
                            placeable.place(w - placeable.width, (h - placeable.height) / 2)
                        }
                    },
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = LibraryEditDragHandleWidth, height = AmTheme.spacing.libraryCategoryRowHeight)
                        .then(
                            if (dragHandleTestTag != null) Modifier.testTag(dragHandleTestTag) else Modifier,
                        )
                        .graphicsLayer {
                            alpha = editProgress().coerceIn(0f, 1f)
                        },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Image(
                        painter = rememberVectorPainter(reorderIcon),
                        contentDescription = stringResource(R.string.bm_library_drag_reorder_a11y),
                        colorFilter = ColorFilter.tint(
                            if (isDragging) colors.brandPrimary else colors.labelTertiary,
                        ),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        if (!editMode) {
            Image(
                painter = rememberVectorPainter(chevronIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.labelTertiary),
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        alpha = (1f - editProgress()).coerceIn(0f, 1f)
                    },
            )
        }
    }
}

@Composable
private fun PluginCustomLibrarySectionRow(
    icon: ImageVector,
    chevronIcon: ImageVector,
    title: String,
    titleStyle: androidx.compose.ui.text.TextStyle,
    subtitle: String?,
    countLabel: String,
    rowShape: Shape,
    expandKey: MochiCardExpandKey,
    expandSourceId: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val rowInteractionSource = remember { MutableInteractionSource() }
    val hasSubtitle = !subtitle.isNullOrBlank()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(if (hasSubtitle) 60.dp else AmTheme.spacing.libraryCategoryRowHeight)
            .clip(rowShape)
            .weiloTrackRowPressFeedback(
                shape = rowShape,
                interactionSource = rowInteractionSource,
            )
            .testTag(testTag)
            .clickable(
                interactionSource = rowInteractionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.mochiCardExpandSharedSource(
                    key = expandKey,
                    sourceId = expandSourceId,
                    slot = MochiCardExpandSharedSlot.TITLE,
                ),
            )
            if (hasSubtitle) {
                Text(
                    text = subtitle.orEmpty(),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (countLabel.isNotEmpty() && countLabel != "0") {
            Text(
                text = countLabel,
                style = AmTheme.typography.subhead.tabularNumbers,
                color = colors.labelSecondary,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Image(
            painter = rememberVectorPainter(chevronIcon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(colors.labelTertiary),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun LibraryCategoryKey.vectorIcon(): ImageVector = when (this) {
    LibraryCategoryKey.DOWNLOADS -> WeiloMochiIcons.cloudDownload(selected = false)
    LibraryCategoryKey.PLAYLISTS -> WeiloMochiIcons.listView(selected = false)
    LibraryCategoryKey.ARTISTS -> WeiloMochiIcons.people(selected = false)
    LibraryCategoryKey.ALBUMS -> WeiloMochiIcons.albums(selected = false)
    LibraryCategoryKey.SONGS -> WeiloMochiIcons.musicalNote(selected = false)
    LibraryCategoryKey.GENRES -> WeiloMochiIcons.musicalNotes(selected = false)
    LibraryCategoryKey.STARRED -> WeiloMochiIcons.star(selected = false)
    LibraryCategoryKey.MUSIC_FOLDERS -> WeiloMochiIcons.folder(selected = false)
    LibraryCategoryKey.PODCASTS -> WeiloMochiIcons.podcast(selected = false)
}
