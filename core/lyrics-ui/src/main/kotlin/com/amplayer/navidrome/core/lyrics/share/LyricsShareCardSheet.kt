package com.amplayer.navidrome.core.lyrics.share

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiContract
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Stable functional interface for asynchronously loading a cover [Bitmap] during share card export.
 */
@Stable
fun interface CoverBitmapProvider {
    suspend fun loadCoverBitmap(): Bitmap?
}

/**
 * Apple Music style lyric share card editor sheet (M5.7).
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
) {
    val context = LocalContext.current
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()

    val selectableLines = remember(track) {
        track.lines.filter { !it.isInterlude && it.text.isNotBlank() }.toImmutableList()
    }
    val defaultIndex = remember(selectableLines, initialLineIndex) {
        if (selectableLines.isEmpty()) -1
        else (initialLineIndex ?: 0).coerceIn(0, selectableLines.lastIndex)
    }

    var selectionStart by remember(track.songId, defaultIndex) { mutableStateOf(defaultIndex) }
    var selectionEnd by remember(track.songId, defaultIndex) { mutableStateOf(defaultIndex) }
    var cardTheme by remember { mutableStateOf(LyricsShareCardTheme.FLUID_DARK) }
    var includeTranslation by remember { mutableStateOf(track.hasTranslation) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isExporting by remember { mutableStateOf(false) }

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xF2121216))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .testTag("lyrics_share_card_sheet"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "分享歌词", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Box(
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(Color.White.copy(alpha = 0.14f))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
                    .testTag("lyrics_share_close"),
            ) {
                Text(text = "完成", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        LyricsShareCardPreview(
            model = cardModel,
            coverRequest = coverRequest,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lyrics_share_preview"),
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (themeOption in LyricsShareCardTheme.entries) {
                val active = cardTheme == themeOption
                Box(
                    modifier = Modifier
                        .clip(AmShapes.Pill)
                        .background(if (active) Color.White else Color.White.copy(alpha = 0.14f))
                        .clickable {
                            haptics.tick()
                            cardTheme = themeOption
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("lyrics_share_theme_${themeOption.name}"),
                ) {
                    Text(
                        text = themeOption.label,
                        color = if (active) Color.Black else Color.White.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (track.hasTranslation) {
                Box(
                    modifier = Modifier
                        .clip(AmShapes.Pill)
                        .background(if (includeTranslation) Color.White else Color.White.copy(alpha = 0.14f))
                        .clickable {
                            haptics.tick()
                            includeTranslation = !includeTranslation
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("lyrics_share_toggle_translation"),
                ) {
                    Text(
                        text = "含译文",
                        color = if (includeTranslation) Color.Black else Color.White.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "选择连续歌词（已选 ${selectedLines.size}/${LyricsUiContract.MAX_SHARE_LINES} 行）",
            color = Color.White.copy(alpha = 0.62f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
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
            modifier = Modifier.weight(1f),
        )

        if (!statusMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = statusMessage!!,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
                modifier = Modifier.testTag("lyrics_share_status"),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(AmShapes.Pill)
                    .background(Color.White.copy(alpha = 0.16f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.28f), AmShapes.Pill)
                    .clickable(enabled = !isExporting && selectedLines.isNotEmpty()) {
                        haptics.confirm()
                        isExporting = true
                        scope.launch {
                            val coverBmp = runCatching { coverBitmapProvider?.loadCoverBitmap() }.getOrNull()
                            val cardBmp = withContext(Dispatchers.Default) {
                                LyricsShareCardRenderer.renderCardBitmap(cardModel, coverBmp)
                            }
                            val result = LyricsShareExporter.saveBitmapToGallery(context, cardBmp, songTitle)
                            cardBmp.recycle()
                            statusMessage = if (result.isSuccess) "已保存到相册" else "保存失败，请稍后重试"
                            isExporting = false
                        }
                    }
                    .testTag("lyrics_share_save_gallery")
                    .semantics { contentDescription = "保存歌词卡片到相册" },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "保存到相册", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(AmShapes.Pill)
                    .background(Color.White)
                    .clickable(enabled = !isExporting && selectedLines.isNotEmpty()) {
                        haptics.confirm()
                        isExporting = true
                        scope.launch {
                            val coverBmp = runCatching { coverBitmapProvider?.loadCoverBitmap() }.getOrNull()
                            val cardBmp = withContext(Dispatchers.Default) {
                                LyricsShareCardRenderer.renderCardBitmap(cardModel, coverBmp)
                            }
                            val intentResult = LyricsShareExporter.createShareIntent(context, cardBmp)
                            cardBmp.recycle()
                            intentResult.onSuccess { chooser ->
                                runCatching { context.startActivity(chooser) }
                                    .onFailure { statusMessage = "无法打开系统分享面板" }
                            }.onFailure {
                                statusMessage = "生成分享卡片失败"
                            }
                            isExporting = false
                        }
                    }
                    .testTag("lyrics_share_system_send")
                    .semantics { contentDescription = "分享歌词海报" },
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "分享海报", color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
