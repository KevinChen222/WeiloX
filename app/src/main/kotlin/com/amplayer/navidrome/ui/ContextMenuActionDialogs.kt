package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheetContent
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.ui.common.formatEpisodePublishDate
import com.amplayer.navidrome.ui.player.formatPlayerTime
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text

internal fun buildMediaInfoRows(
    song: Song,
    context: Context? = null,
): List<Pair<String, String>> {
    val ctx = resolveMenuContext(context)
    val sep = ctx.menuStr(R.string.bm_list_separator, ", ")
    return buildList {
        val podcastMeta = song.podcastEpisodeMeta
        if (podcastMeta != null) {
            add(ctx.menuStr(R.string.bm_media_info_episode, "Episode") to song.title)
            val showTitle = podcastMeta.podcastTitle.trim().ifBlank { song.albumTitle?.trim().orEmpty() }
            showTitle.takeIf { it.isNotEmpty() }?.let {
                add(ctx.menuStr(R.string.bm_media_info_podcast, "Podcast") to it)
            }
            val host = song.artists.joinToString(sep) { it.name }.ifBlank { song.displayArtist }
            host.takeIf { it.isNotBlank() }?.let {
                add(ctx.menuStr(R.string.bm_media_info_host, "Host") to it)
            }
            podcastMeta.episodeNumber?.takeIf { it > 0 }?.let {
                add(ctx.menuStr(R.string.bm_media_info_episode_number, "Episode #") to "#$it")
            }
            val publishDate = formatEpisodePublishDate(podcastMeta.publishedAtEpochMs, context = ctx)
            publishDate.takeIf { it.isNotEmpty() }?.let {
                add(ctx.menuStr(R.string.bm_media_info_publish_date, "Published") to it)
            }
            song.durationMs.takeIf { it > 0L }?.let {
                add(ctx.menuStr(R.string.bm_media_info_duration, "Duration") to formatPlayerTime(it))
            }
            podcastMeta.episodeDescription?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(ctx.menuStr(R.string.bm_media_info_episode_desc, "Description") to it)
            }
            add(
                ctx.menuStr(R.string.bm_media_info_source, "Source") to if (song.serverId.isPluginId) {
                    ctx.menuStr(R.string.bm_media_info_source_plugin, "Plugin Extension")
                } else {
                    ctx.menuStr(R.string.bm_media_info_source_server, "Server Library")
                },
            )
            return@buildList
        }
        add(ctx.menuStr(R.string.bm_media_info_track, "Track") to song.title)
        val artists = song.artists.joinToString(sep) { it.name }.ifBlank { song.displayArtist }
        artists.takeIf { it.isNotBlank() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_artist, "Artist") to it)
        }
        song.albumTitle?.takeIf { it.isNotBlank() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_album, "Album") to it)
        }
        val albumArtists = song.albumArtists.joinToString(sep) { it.name }.ifBlank { song.displayAlbumArtist.orEmpty() }
        albumArtists.takeIf { it.isNotBlank() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_album_artist, "Album Artist") to it)
        }
        song.composers.filter { it.isNotBlank() }.joinToString(sep).takeIf { it.isNotEmpty() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_composer, "Composer") to it)
        }
        song.genres.filter { it.isNotBlank() }.joinToString(sep).takeIf { it.isNotEmpty() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_genre, "Genre") to it)
        }
        song.year?.takeIf { it > 0 }?.let {
            add(ctx.menuStr(R.string.bm_media_info_year, "Year") to it.toString())
        }
        song.trackNumber?.takeIf { it > 0 }?.let {
            add(ctx.menuStr(R.string.bm_media_info_track_number, "Track #") to it.toString())
        }
        add(ctx.menuStr(R.string.bm_media_info_disc_number, "Disc #") to song.discNumber.toString())
        song.durationMs.takeIf { it > 0L }?.let {
            add(ctx.menuStr(R.string.bm_media_info_duration, "Duration") to formatPlayerTime(it))
        }
        song.sizeBytes.takeIf { it > 0L }?.let { bytes ->
            add(
                ctx.menuStr(R.string.bm_media_info_file_size, "File Size") to
                    String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0)),
            )
        }
        val isLocal = song.serverId.isLocalFolderId
        val path = if (isLocal) LocalCuePlaybackPath.sourceUri(song.path) else song.path
        path?.takeIf { it.isNotBlank() }?.let {
            add(ctx.menuStr(R.string.bm_media_info_path, "Path") to it)
        }
        add(
            ctx.menuStr(R.string.bm_media_info_source, "Source") to when {
                isLocal -> ctx.menuStr(R.string.bm_media_info_source_local, "Local Folder")
                song.serverId.isPluginId -> ctx.menuStr(R.string.bm_media_info_source_plugin, "Plugin Extension")
                else -> ctx.menuStr(R.string.bm_media_info_source_server, "Server Library")
            },
        )
    }
}

@Composable
internal fun MediaInfoDialog(
    song: Song,
    onDismiss: () -> Unit,
    visible: Boolean = true,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val rows = buildMediaInfoRows(song = song, context = context)

    if (visible) {
        RegisterAutomationOverlay("dialog.media_info", "*", onDismiss, listOf("dialog.media_info."))
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = stringResource(R.string.bm_media_info_title),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.bm_ok),
                role = MochiDialogActionRole.Primary,
                onClick = onDismiss,
            ),
        ),
        modifier = Modifier
            .automationTarget("dialog.media_info", AutomationTargetType.DIALOG, interactive = false)
            .testTag("media_info_dialog_title"),
    ) {
        WeiloMochiDialogScrollContent {
            rows.forEachIndexed { index, (label, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(0.4f),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                    Text(
                        text = value,
                        modifier = Modifier.weight(0.6f),
                        style = AmTheme.typography.subhead.tabularNumbers.copy(
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.End,
                        ),
                        color = colors.labelPrimary,
                    )
                }
                if (index < rows.lastIndex) {
                    AmHairlineDivider()
                }
            }
        }
    }
}

@Composable
internal fun MultiArtistPickerDialog(
    artists: ImmutableList<ArtistRef>,
    onSelectArtist: (ArtistRef) -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
) {
    val colors = AmTheme.colors
    if (visible) {
        RegisterAutomationOverlay("dialog.artist_picker", "*", onDismiss, listOf("dialog.artist_picker."))
    }
    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Medium,
        title = stringResource(R.string.bm_pick_artist_title),
        actions = {
            WeiloMochiButton(
                onClick = onDismiss,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.automationTarget("dialog.artist_picker.cancel", AutomationTargetType.BUTTON, onClick = onDismiss),
            ) {
                Text(
                    text = stringResource(R.string.bm_cancel),
                    style = AmTheme.typography.subhead,
                    color = colors.labelSecondary,
                )
            }
        },
        modifier = Modifier
            .automationTarget("dialog.artist_picker", AutomationTargetType.DIALOG, interactive = false)
            .testTag("artist_picker_dialog_title"),
    ) {
        WeiloMochiSheetContent {
            WeiloMochiListCard {
                artists.forEach { ref ->
                    val selectAction = {
                        onDismiss()
                        onSelectArtist(ref)
                    }
                    WeiloMochiListRow(
                        title = ref.name,
                        chevron = true,
                        modifier = Modifier
                            .automationTarget("dialog.artist_picker.item", AutomationTargetType.BUTTON, label = ref.name, entryId = ref.id, onClick = selectAction)
                            .testTag("artist_picker_item_${ref.id}"),
                        onClick = selectAction,
                    )
                }
            }
        }
    }
}
