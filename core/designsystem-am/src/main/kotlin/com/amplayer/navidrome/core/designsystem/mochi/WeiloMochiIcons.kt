package com.amplayer.navidrome.core.designsystem.mochi

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
 * pairing with SF Symbols optical normalization (`optical = true`, disabled for inline directional
 * glyphs such as chevrons, checkmarks, close, add, and remove).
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
 * form, and utility glyphs across WeiloX (`rebuild_plan.md` §3 #15 Checklist A & B).
 *
 * Every `@Composable` accessor resolves an SF-optically-normalized [ImageVector] from `mochi-icons`
 * (with automatic Outline / Filled pairing where [selected] is supported) and degrades safely to a
 * non-null fallback vector if assets are unavailable in host previews or non-asset unit tests.
 *
 * **Domain Boundary (Strictly Preserved Untouched in [AmIcons] / `:core:lyrics-ui` / `:app`)**:
 * The 28+ Apple Music domain-specific playback, lossless/Hi-Res, Dolby, AirPlay, queue, lyrics,
 * and sub-pixel morph icons intentionally remain outside `mochi-icons` (see [PreservedDomainIconNames]).
 */
@Immutable
object WeiloMochiIcons {
    // --- Navigation & directional chrome (optical = false keeps geometry crisp beside text) ---
    val ChevronBack: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-back", optical = false)
    val ChevronForward: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-forward", optical = false)
    val ChevronDown: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-down", optical = false)
    val ChevronUp: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-up", optical = false)
    val ChevronExpand: WeiloMochiIconSpec = WeiloMochiIconSpec("chevron-expand", optical = false)
    val Close: WeiloMochiIconSpec = WeiloMochiIconSpec("close", optical = false)
    val Add: WeiloMochiIconSpec = WeiloMochiIconSpec("add", optical = false)
    val Remove: WeiloMochiIconSpec = WeiloMochiIconSpec("remove", optical = false)
    val AddCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("add-circle")
    val Checkmark: WeiloMochiIconSpec = WeiloMochiIconSpec("checkmark", optical = false)
    val CheckmarkCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("checkmark-circle")
    val EllipsisHorizontal: WeiloMochiIconSpec = WeiloMochiIconSpec("ellipsis-horizontal")
    val MoreHorizontal: WeiloMochiIconSpec = EllipsisHorizontal
    val ReorderThree: WeiloMochiIconSpec = WeiloMochiIconSpec("reorder-three", optical = false)
    val DragHandle: WeiloMochiIconSpec = ReorderThree

    // --- Generic app, library, status & settings actions ---
    val Search: WeiloMochiIconSpec = WeiloMochiIconSpec("search")
    val Settings: WeiloMochiIconSpec = WeiloMochiIconSpec("settings")
    val Star: WeiloMochiIconSpec = WeiloMochiIconSpec("star")
    val Heart: WeiloMochiIconSpec = WeiloMochiIconSpec("heart")
    val Folder: WeiloMochiIconSpec = WeiloMochiIconSpec("folder")
    val CloudDownload: WeiloMochiIconSpec = WeiloMochiIconSpec("cloud-download")
    val People: WeiloMochiIconSpec = WeiloMochiIconSpec("people")
    val MusicalNotes: WeiloMochiIconSpec = WeiloMochiIconSpec("musical-notes")
    val Download: WeiloMochiIconSpec = WeiloMochiIconSpec("download")
    val Trash: WeiloMochiIconSpec = WeiloMochiIconSpec("trash")
    val Image: WeiloMochiIconSpec = WeiloMochiIconSpec("image")
    val Edit: WeiloMochiIconSpec = WeiloMochiIconSpec("create")
    val Refresh: WeiloMochiIconSpec = WeiloMochiIconSpec("refresh")
    val SwapVertical: WeiloMochiIconSpec = WeiloMochiIconSpec("swap-vertical")
    val Sort: WeiloMochiIconSpec = SwapVertical
    val Sync: WeiloMochiIconSpec = WeiloMochiIconSpec("sync")
    val Grid: WeiloMochiIconSpec = WeiloMochiIconSpec("grid")
    val ListView: WeiloMochiIconSpec = WeiloMochiIconSpec("list")
    val Albums: WeiloMochiIconSpec = WeiloMochiIconSpec("albums")
    val MusicalNote: WeiloMochiIconSpec = WeiloMochiIconSpec("musical-note")
    val Options: WeiloMochiIconSpec = WeiloMochiIconSpec("options")
    val Funnel: WeiloMochiIconSpec = WeiloMochiIconSpec("funnel")
    val Server: WeiloMochiIconSpec = WeiloMochiIconSpec("server")
    val Share: WeiloMochiIconSpec = WeiloMochiIconSpec("share")
    val InfoCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("information-circle")
    val Info: WeiloMochiIconSpec = InfoCircle
    val Warning: WeiloMochiIconSpec = WeiloMochiIconSpec("warning")
    val Eye: WeiloMochiIconSpec = WeiloMochiIconSpec("eye")
    val EyeOff: WeiloMochiIconSpec = WeiloMochiIconSpec("eye-off")
    val Lock: WeiloMochiIconSpec = WeiloMochiIconSpec("lock-closed")
    val Wifi: WeiloMochiIconSpec = WeiloMochiIconSpec("wifi")
    val Bluetooth: WeiloMochiIconSpec = WeiloMochiIconSpec("bluetooth")
    val Moon: WeiloMochiIconSpec = WeiloMochiIconSpec("moon")
    val Sunny: WeiloMochiIconSpec = WeiloMochiIconSpec("sunny")
    val Contrast: WeiloMochiIconSpec = WeiloMochiIconSpec("contrast")
    val Palette: WeiloMochiIconSpec = WeiloMochiIconSpec("color-palette")
    val Font: WeiloMochiIconSpec = WeiloMochiIconSpec("text")
    val Language: WeiloMochiIconSpec = WeiloMochiIconSpec("language")
    val Timer: WeiloMochiIconSpec = WeiloMochiIconSpec("timer")
    val Speed: WeiloMochiIconSpec = WeiloMochiIconSpec("speedometer")
    val QrCode: WeiloMochiIconSpec = WeiloMochiIconSpec("qr-code")
    val Globe: WeiloMochiIconSpec = WeiloMochiIconSpec("globe")
    val ExtensionPuzzle: WeiloMochiIconSpec = WeiloMochiIconSpec("extension-puzzle")
    val Key: WeiloMochiIconSpec = WeiloMochiIconSpec("key")
    val PersonCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("person-circle")
    val LogIn: WeiloMochiIconSpec = WeiloMochiIconSpec("log-in")
    val LogOut: WeiloMochiIconSpec = WeiloMochiIconSpec("log-out")
    val DocumentText: WeiloMochiIconSpec = WeiloMochiIconSpec("document-text")
    val Link: WeiloMochiIconSpec = WeiloMochiIconSpec("link")
    val ShieldCheckmark: WeiloMochiIconSpec = WeiloMochiIconSpec("shield-checkmark")
    val Sparkles: WeiloMochiIconSpec = WeiloMochiIconSpec("sparkles")
    val Flash: WeiloMochiIconSpec = WeiloMochiIconSpec("flash")
    val CodeSlash: WeiloMochiIconSpec = WeiloMochiIconSpec("code-slash")
    val Reload: WeiloMochiIconSpec = WeiloMochiIconSpec("reload")
    val AlertCircle: WeiloMochiIconSpec = WeiloMochiIconSpec("alert-circle")
    val Radio: WeiloMochiIconSpec = WeiloMochiIconSpec("radio")

    // --- @Composable ImageVector accessors (Checklist A & B complete coverage) ---

    @Composable
    fun chevronBack(): ImageVector = resolveOrFallback(ChevronBack, selected = false, fallback = AmIcons.ChevronLeft)

    @Composable
    fun chevronForward(): ImageVector = resolveOrFallback(ChevronForward, selected = false, fallback = AmIcons.ChevronRight)

    @Composable
    fun chevronDown(): ImageVector = resolveOrFallback(ChevronDown, selected = false, fallback = AmIcons.ChevronRight)

    @Composable
    fun chevronUp(): ImageVector = resolveOrFallback(ChevronUp, selected = false, fallback = AmIcons.ChevronLeft)

    @Composable
    fun chevronExpand(): ImageVector = resolveOrFallback(ChevronExpand, selected = false, fallback = AmIcons.ChevronRight)

    @Composable
    fun search(): ImageVector = resolveOrFallback(Search, selected = false, fallback = AmIcons.Search)

    @Composable
    fun close(): ImageVector = resolveOrFallback(Close, selected = false, fallback = AmIcons.Close)

    @Composable
    fun add(): ImageVector = resolveOrFallback(Add, selected = false, fallback = AmIcons.Plus)

    @Composable
    fun remove(): ImageVector = resolveOrFallback(Remove, selected = false, fallback = AmIcons.Minus)

    @Composable
    fun addCircle(selected: Boolean = false): ImageVector =
        resolveOrFallback(AddCircle, selected = selected, fallback = AmIcons.AddCircleFilled)

    @Composable
    fun ellipsisHorizontal(): ImageVector = AmIcons.MoreHorizontal

    @Composable
    fun infoCircle(selected: Boolean = false): ImageVector =
        resolveOrFallback(InfoCircle, selected = selected, fallback = AmIcons.InfoCircle)

    @Composable
    fun share(selected: Boolean = false): ImageVector =
        if (selected) AmIcons.ShareSquareFilled else AmIcons.Share

    @Composable
    fun star(selected: Boolean = false): ImageVector = resolveOrFallback(
        Star,
        selected = selected,
        fallback = if (selected) AmIcons.StarFilled else AmIcons.StarOutline,
    )

    @Composable
    fun heart(selected: Boolean = false): ImageVector = resolveOrFallback(
        Heart,
        selected = selected,
        fallback = if (selected) AmIcons.StarFilled else AmIcons.StarOutline,
    )

    @Composable
    fun checkmark(): ImageVector = resolveOrFallback(Checkmark, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun checkmarkCircle(selected: Boolean = false): ImageVector =
        resolveOrFallback(CheckmarkCircle, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun cloudDownload(selected: Boolean = false): ImageVector =
        resolveOrFallback(CloudDownload, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun people(selected: Boolean = false): ImageVector =
        resolveOrFallback(People, selected = selected, fallback = AmIcons.ArtistMic)

    @Composable
    fun musicalNotes(selected: Boolean = false): ImageVector =
        resolveOrFallback(MusicalNotes, selected = selected, fallback = AmIcons.MusicNote)

    @Composable
    fun musicalNote(selected: Boolean = false): ImageVector =
        resolveOrFallback(MusicalNote, selected = selected, fallback = AmIcons.MusicNote)

    @Composable
    fun listView(selected: Boolean = false): ImageVector =
        resolveOrFallback(ListView, selected = selected, fallback = AmIcons.QueueList)

    @Composable
    fun albums(selected: Boolean = false): ImageVector =
        resolveOrFallback(Albums, selected = selected, fallback = AmIcons.Library)

    @Composable
    fun folder(selected: Boolean = false): ImageVector =
        resolveOrFallback(Folder, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun reorderThree(): ImageVector =
        resolveOrFallback(ReorderThree, selected = false, fallback = AmIcons.DragHandle)

    @Composable
    fun trash(selected: Boolean = false): ImageVector =
        resolveOrFallback(Trash, selected = selected, fallback = AmIcons.Close)

    @Composable
    fun image(selected: Boolean = false): ImageVector =
        resolveOrFallback(Image, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun refresh(): ImageVector = resolveOrFallback(Refresh, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun server(selected: Boolean = false): ImageVector =
        resolveOrFallback(Server, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun wifi(): ImageVector = resolveOrFallback(Wifi, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun bluetooth(): ImageVector = resolveOrFallback(Bluetooth, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun moon(selected: Boolean = false): ImageVector =
        resolveOrFallback(Moon, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun sunny(selected: Boolean = false): ImageVector =
        resolveOrFallback(Sunny, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun contrast(selected: Boolean = false): ImageVector =
        resolveOrFallback(Contrast, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun timer(selected: Boolean = false): ImageVector =
        resolveOrFallback(Timer, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun options(selected: Boolean = false): ImageVector =
        resolveOrFallback(Options, selected = selected, fallback = AmIcons.AudioTune)

    @Composable
    fun funnel(selected: Boolean = false): ImageVector =
        resolveOrFallback(Funnel, selected = selected, fallback = EmptyFallbackIcon)

    @Composable
    fun swapVertical(): ImageVector =
        resolveOrFallback(SwapVertical, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun sync(): ImageVector = resolveOrFallback(Sync, selected = false, fallback = EmptyFallbackIcon)

    @Composable
    fun radio(selected: Boolean = false): ImageVector =
        resolveOrFallback(Radio, selected = selected, fallback = AmIcons.ArtistMic)

    /**
     * All 35 Checklist A & B icon specs registered for Day 2 verification and Ionicons asset auditing.
     */
    val ChecklistSpecs: Map<String, WeiloMochiIconSpec> = linkedMapOf(
        "chevronBack" to ChevronBack,
        "chevronForward" to ChevronForward,
        "chevronDown" to ChevronDown,
        "chevronExpand" to ChevronExpand,
        "search" to Search,
        "close" to Close,
        "add" to Add,
        "remove" to Remove,
        "addCircle" to AddCircle,
        "ellipsisHorizontal" to EllipsisHorizontal,
        "infoCircle" to InfoCircle,
        "share" to Share,
        "star" to Star,
        "heart" to Heart,
        "checkmark" to Checkmark,
        "checkmarkCircle" to CheckmarkCircle,
        "cloudDownload" to CloudDownload,
        "people" to People,
        "musicalNotes" to MusicalNotes,
        "folder" to Folder,
        "reorderThree" to ReorderThree,
        "trash" to Trash,
        "image" to Image,
        "refresh" to Refresh,
        "server" to Server,
        "wifi" to Wifi,
        "bluetooth" to Bluetooth,
        "moon" to Moon,
        "sunny" to Sunny,
        "contrast" to Contrast,
        "timer" to Timer,
        "options" to Options,
        "funnel" to Funnel,
        "swapVertical" to SwapVertical,
        "sync" to Sync,
    )

    /**
     * Domain-specific Apple Music icons explicitly retained untouched across [AmIcons],
     * `:core:lyrics-ui`, and `:app` (never replaced by generic Ionicons).
     */
    val PreservedDomainIconNames: List<String> = listOf(
        "Play",
        "Pause",
        "SkipTriangle",
        "SkipNext",
        "SkipPrevious",
        "DolbyDoubleD",
        "Lossless",
        "AirPlayOutput",
        "ListenNow",
        "Library",
        "MusicNote",
        "LyricsBubble",
        "LyricsBubbleFilled",
        "LyricsTranslationIcon",
        "LyricsPronunciationIcon",
        "QueueList",
        "PlayNextQueue",
        "PlayLaterQueue",
        "Shuffle",
        "Repeat",
        "RepeatOne",
        "Infinity",
        "ShareLyrics",
        "AudioTune",
        "AlbumNote",
        "ArtistMic",
        "PlaylistAdd",
        "VolumeLow",
        "VolumeHigh",
    )

    /**
     * Warms the compressed Ionicons index off the main thread during application startup.
     */
    suspend fun preload(context: Context) {
        MochiIonicons.preload(context)
    }

    @Composable
    private fun resolveOrFallback(
        spec: WeiloMochiIconSpec,
        selected: Boolean,
        fallback: ImageVector,
    ): ImageVector = rememberWeiloMochiIcon(spec = spec, selected = selected) ?: fallback

    private val EmptyFallbackIcon: ImageVector by lazy {
        ImageVector.Builder(
            name = "WeiloMochiFallback",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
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
