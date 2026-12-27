package com.amplayer.navidrome.core.lyrics.share

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.RegisterAutomationOverlayHook
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import java.util.Locale
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.LocalAmCustomFontFamily
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiContract
import com.amplayer.navidrome.core.model.LyricsTrack
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCarousel
import ui.feice.mochi.basic.MochiPageControl
import ui.feice.mochi.basic.MochiPageControlDefaults
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.shape.MochiContinuity

private val ShareSheetTopShape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    ContinuousRoundedRectangle(
        topStart = AmShapes.SheetTopRadius,
        topEnd = AmShapes.SheetTopRadius,
        bottomStart = 0.dp,
        bottomEnd = 0.dp,
        continuity = MochiContinuity,
    )
}

private enum class ShareExportAction {
    SAVE_GALLERY,
    SYSTEM_SHARE,
}

/**
 * Stable functional interface for asynchronously loading a cover [Bitmap] during share card export.
 */
@Stable
fun interface CoverBitmapProvider {
    suspend fun loadCoverBitmap(): Bitmap?
}

private inline fun <R> runShareCatching(block: () -> R): Result<R> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}

/**
 * Apple Music style lyric share card editor sheet.
 *
 * Allows selecting 1..6 contiguous lyric lines, switching light/dark fluid card palettes,
 * previewing the poster live, saving to gallery (`MediaStore`), or sharing PNG via `ACTION_SEND`.
 */
@Composable
fun LyricsShareCardSheet(
    track: LyricsTrack,
    songTitle: String,
    artistName: String,
    palette: ArtworkPalette,
    coverRequest: SubsonicCoverRequest?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    initialLineIndex: Int? = null,
    albumTitle: String? = null,
    coverBitmapProvider: CoverBitmapProvider? = null,
    actionsEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()
    val customFontFamily = LocalAmCustomFontFamily.current
    val effectiveFontFamily = customFontFamily ?: FontFamily.Default
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val shareTypefaces = remember(customFontFamily, fontFamilyResolver) {
        resolveLyricsShareCardTypefaces(
            customFontFamily = customFontFamily,
            fontFamilyResolver = fontFamilyResolver,
        )
    }

    val selectableLines = remember(track) {
        track.lines.filter(::isSelectableShareLine).toImmutableList()
    }
    val defaultIndex = remember(track, initialLineIndex) {
        resolveInitialSelectableLineIndex(
            trackLines = track.lines,
            initialTrackLineIndex = initialLineIndex,
        )
    }

    var selectionStart by remember(track.songId, defaultIndex) { mutableStateOf(defaultIndex) }
    var selectionEnd by remember(track.songId, defaultIndex) { mutableStateOf(defaultIndex) }
    val selectorListState = rememberLazyListState(
        initialFirstVisibleItemIndex = computeInitialSelectorScrollIndex(
            targetIndex = defaultIndex,
            itemCount = selectableLines.size,
        ),
    )
    LaunchedEffect(track.songId, defaultIndex, selectableLines.size) {
        if (defaultIndex < 0 || selectableLines.isEmpty()) return@LaunchedEffect
        val viewportHeightPx = snapshotFlow {
            val info = selectorListState.layoutInfo
            info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding
        }.first { it > 0 }
        val visibleItems = selectorListState.layoutInfo.visibleItemsInfo
        val estimatedItemHeightPx = visibleItems.firstOrNull { it.index == defaultIndex }?.size
            ?: if (visibleItems.isNotEmpty()) {
                visibleItems.sumOf { it.size } / visibleItems.size
            } else {
                0
            }
        val target = computeSelectorScrollTarget(
            targetIndex = defaultIndex,
            itemCount = selectableLines.size,
            viewportHeightPx = viewportHeightPx,
            estimatedItemHeightPx = estimatedItemHeightPx,
        )
        selectorListState.scrollToItem(
            index = target.index,
            scrollOffset = target.scrollOffsetPx,
        )
    }
    val themeOptions = LyricsShareCardTheme.entries
    var cardTheme by remember { mutableStateOf(LyricsShareCardTheme.FLUID_DARK) }
    val pagerState = rememberPagerState(
        initialPage = themeOptions.indexOf(cardTheme).coerceAtLeast(0),
        pageCount = { themeOptions.size },
    )
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.currentPage }
            .collect { (scrolling, page) ->
                if (!scrolling) {
                    val settledTheme = themeOptions.getOrNull(page)
                    if (settledTheme != null && settledTheme != cardTheme) {
                        cardTheme = settledTheme
                    }
                }
            }
    }
    var includeTranslation by remember { mutableStateOf(track.hasTranslation) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var lastVisibleStatusMessage by remember { mutableStateOf("") }
    var activeExportAction by remember { mutableStateOf<ShareExportAction?>(null) }
    val isExporting = activeExportAction != null
    val latestActionsEnabled by rememberUpdatedState(actionsEnabled)

    val selectedLines = remember(selectableLines, selectionStart, selectionEnd) {
        if (selectableLines.isEmpty() || selectionStart < 0 || selectionEnd < selectionStart) {
            selectableLines.take(1).toImmutableList()
        } else {
            selectableLines.subList(
                selectionStart.coerceIn(0, selectableLines.lastIndex),
                (selectionEnd + 1).coerceIn(1, selectableLines.size),
            ).toImmutableList()
        }
    }

    val cardModel = remember(songTitle, artistName, albumTitle, selectedLines, includeTranslation, cardTheme, palette) {
        LyricsShareCardModel(
            songTitle = songTitle,
            artistName = artistName,
            albumTitle = albumTitle,
            selectedLines = selectedLines,
            includeTranslation = includeTranslation,
            theme = cardTheme,
            palette = palette,
        )
    }

    val primaryShareColors = weiloMochiButtonColors(
        style = MochiButtonStyle.Filled,
        onDarkGlass = true,
    ).let { base ->
        remember(base) {
            base.copy(
                container = Color.White,
                content = Color.Black,
                pressedContainer = Color.White.copy(alpha = 0.88f),
                glow = Color.White.copy(alpha = 0.30f),
            )
        }
    }

    val carouselOverscroll = rememberMochiOverscrollEffect()
    val pageControlColors = MochiPageControlDefaults.colors(
        active = Color.White,
        inactive = Color.White.copy(alpha = 0.28f),
        track = Color.White.copy(alpha = 0.16f),
    )

    RegisterAutomationOverlayHook("player.lyrics.share", "*", listOf("player.lyrics.share."), onDismiss)
    val shareTitle = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_action_share)
    val doneLabel = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_done)

    Column(
        modifier = modifier
            .fillMaxSize().clip(ShareSheetTopShape).background(Color(0xF2121216))
            .statusBarsPadding().navigationBarsPadding().padding(vertical = 12.dp)
            .testTag("lyrics_share_card_sheet")
            .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.sheet", role = "dialog", label = shareTitle, interactive = false)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = shareTitle, color = Color.White, fontSize = 20.sp, fontFamily = effectiveFontFamily, fontWeight = FontWeight.Bold)
            WeiloMochiButton(
                onClick = onDismiss, style = MochiButtonStyle.Tonal, onDarkGlass = true, yieldToScroll = false,
                minHeight = 34.dp, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.testTag("lyrics_share_close")
                    .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.close", label = doneLabel, onClick = onDismiss)),
            ) {
                Text(text = doneLabel, color = Color.White, fontSize = 14.sp, fontFamily = effectiveFontFamily, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        MochiCarousel(
            pageCount = themeOptions.size,
            height = 224.dp,
            state = pagerState,
            peek = 16.dp,
            spacing = 10.dp,
            cornerRadius = AmShapes.FloatingSheetCardRadius,
            showPageControl = false,
            modifier = Modifier
                .fillMaxWidth()
                .mochiContainedScroll(carouselOverscroll)
                .testTag("lyrics_share_preview"),
        ) { page ->
            val pageTheme = themeOptions[page]
            val pageModel = remember(cardModel, pageTheme) {
                if (pageTheme == cardModel.theme) cardModel else cardModel.copy(theme = pageTheme)
            }
            LyricsShareCardPreview(
                model = pageModel,
                coverRequest = coverRequest,
                fontFamily = effectiveFontFamily,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        MochiPageControl(
            state = pagerState,
            colors = pageControlColors,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .testTag("lyrics_share_page_control"),
        )

        Spacer(modifier = Modifier.height(8.dp))

        WeiloMochiChipGroup(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            contentPadding = PaddingValues(0.dp),
            spacing = 8.dp,
        ) {
            themeOptions.forEachIndexed { themeIndex, themeOption ->
                val active = cardTheme == themeOption
                val themeLabel = androidx.compose.ui.res.stringResource(themeOption.labelRes)
                val themeKey = themeOption.name.lowercase(Locale.ROOT)
                val onSelectTheme = {
                    haptics.tick()
                    cardTheme = themeOption
                    if (pagerState.currentPage != themeIndex) scope.launch { pagerState.animateScrollToPage(themeIndex) }
                }
                WeiloMochiChip(
                    label = themeLabel, selected = active, onDarkGlass = true, onClick = onSelectTheme,
                    modifier = Modifier.testTag("lyrics_share_theme_${themeOption.name}")
                        .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.theme", label = themeLabel, dataId = themeKey, entryId = themeKey, occurrence = themeIndex + 1, selected = active, onClick = onSelectTheme)),
                )
            }
            if (track.hasTranslation) {
                val includeTransLabel = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_include_translation)
                val onToggleShareTranslation = { haptics.tick(); includeTranslation = !includeTranslation }
                WeiloMochiChip(
                    label = includeTransLabel, selected = includeTranslation, showCheck = true, onDarkGlass = true, onClick = onToggleShareTranslation,
                    modifier = Modifier.testTag("lyrics_share_toggle_translation")
                        .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.toggle_translation", role = "switch", label = includeTransLabel, checked = includeTranslation, onClick = onToggleShareTranslation)),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = androidx.compose.ui.res.stringResource(
                com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_select_lines_hint,
                selectedLines.size,
                LyricsUiContract.MAX_SHARE_LINES,
            ),
            color = Color.White.copy(alpha = 0.62f),
            fontSize = 12.sp,
            fontFamily = effectiveFontFamily,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        Spacer(modifier = Modifier.height(8.dp))

        LyricsShareLineSelectorList(
            lines = selectableLines,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
            includeTranslation = includeTranslation,
            onLineTap = { index ->
                haptics.tick()
                val updated = updateContiguousSelection(
                    start = selectionStart,
                    end = selectionEnd,
                    tapped = index,
                    maxLines = LyricsUiContract.MAX_SHARE_LINES,
                )
                selectionStart = updated.first
                selectionEnd = updated.second
            },
            listState = selectorListState,
            fontFamily = effectiveFontFamily,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 20.dp),
        )

        val hasStatus = !statusMessage.isNullOrBlank()
        if (hasStatus) {
            lastVisibleStatusMessage = statusMessage!!
        }
        MochiBlurVisibility(
            visible = hasStatus,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        ) {
            Text(
                text = lastVisibleStatusMessage, color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp, fontFamily = effectiveFontFamily,
                modifier = Modifier.padding(top = 6.dp).testTag("lyrics_share_status")
                    .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.status", role = "custom", label = lastVisibleStatusMessage, value = statusMessage, interactive = false)),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        val saveGalleryCd = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_save_gallery_cd)
        val sharePosterCd = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_poster_cd)
        val canExport = !isExporting && selectedLines.isNotEmpty()
        val onSaveGallery: () -> Unit = {
            if (latestActionsEnabled && canExport) {
                haptics.confirm()
                activeExportAction = ShareExportAction.SAVE_GALLERY
                val activeTypefaces = shareTypefaces
                scope.launch {
                    val coverBmp = runShareCatching { coverBitmapProvider?.loadCoverBitmap() }.getOrNull()
                    val cardBmp = withContext(Dispatchers.Default) {
                        LyricsShareCardRenderer.renderCardBitmap(model = cardModel, coverBitmap = coverBmp, typefaces = activeTypefaces)
                    }
                    val result = LyricsShareExporter.saveBitmapToGallery(context, cardBmp, songTitle)
                    cardBmp.recycle()
                    statusMessage = context.getString(
                        if (result.isSuccess) com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_saved_to_gallery
                        else com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_save_failed,
                    )
                    activeExportAction = null
                }
            }
        }
        val onSystemShare: () -> Unit = {
            if (latestActionsEnabled && canExport) {
                haptics.confirm()
                activeExportAction = ShareExportAction.SYSTEM_SHARE
                val activeTypefaces = shareTypefaces
                scope.launch {
                    val coverBmp = runShareCatching { coverBitmapProvider?.loadCoverBitmap() }.getOrNull()
                    val cardBmp = withContext(Dispatchers.Default) {
                        LyricsShareCardRenderer.renderCardBitmap(model = cardModel, coverBitmap = coverBmp, typefaces = activeTypefaces)
                    }
                    val intentResult = LyricsShareExporter.createShareIntent(context, cardBmp)
                    cardBmp.recycle()
                    intentResult.onSuccess { chooser ->
                        runShareCatching { context.startActivity(chooser) }.onFailure {
                            statusMessage = context.getString(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_open_chooser_failed)
                        }
                    }.onFailure {
                        statusMessage = context.getString(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_render_failed)
                    }
                    activeExportAction = null
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WeiloMochiButton(
                onClick = onSaveGallery, enabled = canExport, loading = activeExportAction == ShareExportAction.SAVE_GALLERY,
                style = MochiButtonStyle.Tonal, onDarkGlass = true, yieldToScroll = false,
                minHeight = 46.dp, contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.weight(1f).testTag("lyrics_share_save_gallery")
                    .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.save_gallery", label = saveGalleryCd, enabled = canExport, onClick = onSaveGallery))
                    .semantics { contentDescription = saveGalleryCd },
            ) {
                if (activeExportAction == ShareExportAction.SAVE_GALLERY) Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_save_gallery),
                    color = Color.White, fontSize = 15.sp, fontFamily = effectiveFontFamily, fontWeight = FontWeight.SemiBold,
                )
            }

            WeiloMochiButton(
                onClick = onSystemShare, enabled = canExport, loading = activeExportAction == ShareExportAction.SYSTEM_SHARE,
                style = MochiButtonStyle.Filled, onDarkGlass = true, yieldToScroll = false, colors = primaryShareColors,
                minHeight = 46.dp, contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.weight(1f).testTag("lyrics_share_system_send")
                    .automationTargetHook(AutomationTargetHookSpec("player.lyrics.share.system_send", label = sharePosterCd, enabled = canExport, onClick = onSystemShare))
                    .semantics { contentDescription = sharePosterCd },
            ) {
                if (activeExportAction == ShareExportAction.SYSTEM_SHARE) Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_poster),
                    color = Color.Black, fontSize = 15.sp, fontFamily = effectiveFontFamily, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
