package com.amplayer.navidrome.core.designsystem.mochi

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import ui.feice.mochi.icons.MochiIconStyle
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.icons.MochiIoniconDefaults
import ui.feice.mochi.icons.MochiIonicons
import ui.feice.mochi.icons.rememberMochiIonicon
import ui.feice.mochi.theme.LocalContentColor

/**
 * Descriptor for a general UI icon backed by `mochi-icons` (Ionicons 8.1.0, MIT).
 *
 * Supports consistent Outline (unselected / toolbar / menu) and Filled (selected / emphasis / badge)
 * pairing without adding Material Icons Extended APK overhead.
 */
@Immutable
data class WeiloMochiIconSpec(
    val name: String,
    val optical: Boolean = true,
) {
    fun styleFor(selected: Boolean): MochiIconStyle =
        if (selected) MochiIconStyle.Filled else MochiIconStyle.Outline
}

/**
 * Central icon catalog wrapping `mochi-icons` ([MochiIonicons]) for generic navigation, chrome,
 * form, and utility glyphs across WeiloX.
 *
 * **Domain Boundary (Preserved Untouched in [AmIcons])**:
 * The following 22+ Apple Music domain-specific playback, lossless/Hi-Res, queue, lyrics, and
 * sub-pixel morph icons intentionally remain in [AmIcons] and `AmPlaybackMotion.kt`:
 * `Play`, `Pause`, `SkipNext`, `SkipPrevious`, `ListenNow`, `Library`, `MusicNote`, `Shuffle`,
 * `Repeat`, `RepeatOne`, `Infinity`, `QueueList`, `LyricsBubble`, `LyricsBubbleFilled`,
 * `VolumeLow`, `VolumeHigh`, `AudioTune`, `Lossless`, `PlaylistAdd`, `AlbumNote`, `ArtistMic`,
 * `ShareLyrics`, `PlayNextQueue`, `PlayLaterQueue`, `AmPlayPauseMorphIcon`, and `AmSkipRibbonIcon`.
 */
@Immutable
object WeiloMochiIcons {
    // Navigation & directional chrome (optical = false keeps chevron/close geometry crisp beside text)
    val ChevronBack: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-back", optical = false)
    val ChevronForward: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-forward", optical = false)
    val ChevronDown: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-down", optical = false)
    val ChevronUp: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-up", optical = false)
    val Close: WeiloMochiIconSpec = WeiloMochiIconSpec("close", optical = false)
    val Add: WeiloMochiIconSpec = WeiloMochiIconSpec("add", optical = false)
    val Remove: WeiloMochiIconSpec = WeiloMochiIconSpec("remove", optical = false)
    val Checkmark: WeiloMochiIconSpec = WeiloMochiIconSpec("checkmark", optical = false)
    val CheckmarkCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("checkmark-circle")
    val MoreHorizontal: WeiloMochiIconSpec = WeiloMochiIconSpec("ellipsis-horizontal")
    val DragHandle: WeiloMochiIconSpec = WeiloMochiIconSpec("reorder-three", optical = false)

    // Generic app & settings actions
    val Search: WeiloMochiIconSpec = WeiloMochiIconSpec("search")
    val Settings: WeiloMochiIconSpec = WeiloMochiIconSpec("settings")
    val Star: WeiloMochiIconSpec = WeiloMochiIconSpec("star")
    val Heart: WeiloMochiIconSpec = WeiloMochiIconSpec("heart")
    val Folder: WeiloMochiIconSpec = WeiloMochiIconSpec("folder")
    val CloudDownload: WeiloMochiIconSpec = WeiloMochiIconSpec("cloud-download")
    val Download: WeiloMochiIconSpec = WeiloMochiIconSpec("download")
    val Trash: WeiloMochiIconSpec = WeiloMochiIconSpec("trash")
    val Edit: WeiloMochiIconSpec = WeiloMochiIconSpec("create")
    val Refresh: WeiloMochiIconSpec = WeiloMochiIconSpec("refresh")
    val Sort: WeiloMochiIconSpec = WeiloMochiIconSpec("swap-vertical")
    val Grid: WeiloMochiIconSpec = WeiloMochiIconSpec("grid")
    val ListView: WeiloMochiIconSpec = WeiloMochiIconSpec("list")
    val Options: WeiloMochiIconSpec = WeiloMochiIconSpec("options")
    val Server: WeiloMochiIconSpec = WeiloMochiIconSpec("server")
    val Share: WeiloMochiIconSpec = WeiloMochiIconSpec("share")
    val Info: WeiloMochiIconSpec = WeiloMochiIconSpec("information-circle")
    val Warning: WeiloMochiIconSpec = WeiloMochiIconSpec("warning")
    val Eye: WeiloMochiIconSpec = WeiloMochiIconSpec("eye")
    val EyeOff: WeiloMochiIconSpec = WeiloMochiIconSpec("eye-off")
    val Lock: WeiloMochiIconSpec = WeiloMochiIconSpec("lock-closed")
    val Wifi: WeiloMochiIconSpec = WeiloMochiIconSpec("wifi")
    val Palette: WeiloMochiIconSpec = WeiloMochiIconSpec("color-palette")
    val Font: WeiloMochiIconSpec = WeiloMochiIconSpec("text")
    val Language: WeiloMochiIconSpec = WeiloMochiIconSpec("language")
    val Timer: WeiloMochiIconSpec = WeiloMochiIconSpec("time")
    val Speed: WeiloMochiIconSpec = WeiloMochiIconSpec("speedometer")

    /**
     * Domain-specific Apple Music icons explicitly retained in [AmIcons] (never replaced by
     * generic Ionicons). Kept as a documented list for auditability during Days 2–6 migration.
     */
    val PreservedDomainIconNames: List<String> = listOf(
        "Play",
        "Pause",
        "SkipNext",
        "SkipPrevious",
        "ListenNow",
        "Library",
        "MusicNote",
        "Shuffle",
        "Repeat",
        "RepeatOne",
        "Infinity",
        "QueueList",
        "LyricsBubble",
        "LyricsBubbleFilled",
        "VolumeLow",
        "VolumeHigh",
        "AudioTune",
        "Lossless",
        "PlaylistAdd",
        "AlbumNote",
        "ArtistMic",
        "ShareLyrics",
        "PlayNextQueue",
        "PlayLaterQueue",
    )

    /**
     * Warms the compressed Ionicons index off the main thread during application startup.
     */
    suspend fun preload(context: Context) {
        MochiIonicons.preload(context)
    }
}

/**
 * Renders a [WeiloMochiIconSpec] using `mochi-icons`, automatically choosing [MochiIconStyle.Filled]
 * when [selected] is true and [MochiIconStyle.Outline] otherwise.
 */
@Composable
fun WeiloMochiIcon(
    spec: WeiloMochiIconSpec,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    style: MochiIconStyle = spec.styleFor(selected),
    tint: Color = LocalContentColor.current,
    size: Dp = MochiIoniconDefaults.Size,
    contentDescription: String? = null,
) {
    MochiIonicon(
        name = spec.name,
        modifier = modifier,
        style = style,
        tint = tint,
        size = size,
        contentDescription = contentDescription,
        optical = spec.optical,
    )
}

/**
 * Resolves a [WeiloMochiIconSpec] into an [ImageVector] for APIs requiring a vector directly.
 */
@Composable
fun rememberWeiloMochiIcon(
    spec: WeiloMochiIconSpec,
    selected: Boolean = false,
    style: MochiIconStyle = spec.styleFor(selected),
): ImageVector? = rememberMochiIonicon(
    name = spec.name,
    style = style,
    optical = spec.optical,
)
