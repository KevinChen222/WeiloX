package com.amplayer.navidrome.debug.motionlab

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmFloatingGlassTabBar
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.AmTintedPillButton
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.miniplayer.MiniPlayerBar
import com.amplayer.navidrome.core.miniplayer.MiniPlayerUiData
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.AmM0Colors
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerIcons
import com.amplayer.navidrome.ui.LocalAmM0Colors
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.effect.glass.MochiGlassSurface
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiGlassDefaults

internal object ComponentConsistencyLabTags {
    const val SCENE_ROOT: String = "motion_lab_consistency_scene"
    const val CHIP_THEME: String = "consistency_toggle_theme"
    const val CHIP_BACKDROP: String = "consistency_toggle_backdrop"
    const val CHIP_FONT_SCALE: String = "consistency_toggle_font_scale"
    const val CHIP_BACKDROP_ONLY: String = "consistency_toggle_backdrop_only"
    const val BACKDROP_CANVAS: String = "consistency_calibration_backdrop"
    const val SHOWCASE_CONTENT: String = "consistency_showcase_content"
    const val GROUP_DETAIL_CORNER: String = "consistency_group_detail_corner"
    const val GROUP_BOTTOM_CHROME: String = "consistency_group_bottom_chrome"
    const val GROUP_CONTEXT_MENU: String = "consistency_group_context_menu"
    const val GROUP_TRACK_ROWS: String = "consistency_group_track_rows"
    const val GROUP_MOCHI_IOS26: String = "consistency_group_mochi_ios26"
    const val MOCHI_SWITCH: String = "consistency_mochi_switch"
    const val MOCHI_BUTTON_FILLED: String = "consistency_mochi_button_filled"
    const val MOCHI_BUTTON_TONAL: String = "consistency_mochi_button_tonal"
    const val MOCHI_GLASS_SURFACE: String = "consistency_mochi_glass_surface"
    const val DETAIL_BACK: String = "consistency_detail_back"
    const val DETAIL_PRIMARY_ACTION: String = "consistency_detail_star"
    const val DETAIL_MORE: String = "consistency_detail_more"
    const val MINI_PLAYER_SLOT: String = "consistency_mini_player_slot"
    const val TAB_BAR_SLOT: String = "consistency_tab_bar_slot"
    const val TRIGGER_SONG_MENU: String = "consistency_trigger_song_menu"
    const val TRIGGER_ALBUM_MENU: String = "consistency_trigger_album_menu"
    const val ALBUM_ROW_NORMAL: String = "consistency_album_row_normal"
    const val ALBUM_ROW_PLAYING: String = "consistency_album_row_playing"
    const val ALBUM_ROW_MORE_NORMAL: String = "consistency_album_more_normal"
    const val ALBUM_ROW_MORE_PLAYING: String = "consistency_album_more_playing"
    const val PLAYLIST_ROW_NORMAL: String = "consistency_playlist_row_normal"
    const val PLAYLIST_ROW_PLAYING: String = "consistency_playlist_row_playing"
    const val PLAYLIST_ROW_MORE_NORMAL: String = "consistency_playlist_more_normal"
    const val PLAYLIST_ROW_MORE_PLAYING: String = "consistency_playlist_more_playing"
    const val ACTION_STATUS: String = "consistency_action_status"
}

private val LabServerId = ServerId("motion-lab-consistency")

private val SampleArtistRefs = persistentListOf(
    ArtistRef(id = "lab-artist-1", name = "Aurora & Noctis"),
)

private val SampleNormalSong = Song(
    id = "lab-song-1",
    serverId = LabServerId,
    title = "晨光折射序曲 · Morning Refraction",
    albumId = "lab-album-1",
    albumTitle = "透明声学实验室",
    displayArtist = "Aurora & Noctis",
    artistId = "lab-artist-1",
    artists = SampleArtistRefs,
    albumArtists = SampleArtistRefs,
    genres = persistentListOf("Electronic", "Ambient"),
    trackNumber = 1,
    discNumber = 1,
    year = 2026,
    durationMs = 214_000L,
    suffix = "flac",
    bitRateKbps = 1411,
    bitDepth = 24,
    samplingRateHz = 96_000,
    isStarred = true,
)

private val SamplePlayingSong = Song(
    id = "lab-song-2",
    serverId = LabServerId,
    title = "星光玻璃幕墙 · Echoes of 4dp Liquid Glass",
    albumId = "lab-album-1",
    albumTitle = "透明声学实验室",
    displayArtist = "Aurora & Noctis",
    artistId = "lab-artist-1",
    artists = SampleArtistRefs,
    albumArtists = SampleArtistRefs,
    genres = persistentListOf("Electronic", "Ambient"),
    trackNumber = 2,
    discNumber = 1,
    year = 2026,
    durationMs = 248_000L,
    suffix = "flac",
    bitRateKbps = 1680,
    bitDepth = 24,
    samplingRateHz = 96_000,
    isStarred = false,
)

private val SampleAlbum = Album(
    id = "lab-album-1",
    serverId = LabServerId,
    title = "透明声学实验室",
    displayArtist = "Aurora & Noctis",
    artistId = "lab-artist-1",
    artists = SampleArtistRefs,
    albumArtists = SampleArtistRefs,
    year = 2026,
    genres = persistentListOf("Electronic", "Ambient"),
    songCount = 10,
    durationSec = 2_420,
    isStarred = true,
    copyright = "℗ 2026 WeiloX Acoustic Lab",
)

private val ALBUM_ROW_HORIZONTAL_GUTTER = 20.dp
private val ALBUM_ROW_NUMBER_SLOT_WIDTH = 22.dp
private val ALBUM_ROW_NUMBER_TITLE_GAP = 10.dp
private val ALBUM_ROW_DIVIDER_START_INDENT =
    ALBUM_ROW_HORIZONTAL_GUTTER + ALBUM_ROW_NUMBER_SLOT_WIDTH + ALBUM_ROW_NUMBER_TITLE_GAP
private val ALBUM_ROW_MIN_HEIGHT = 52.dp
private val ALBUM_ROW_MORE_END_PADDING = 10.dp

/**
 * Debug-only Scene 7 ("组件一致性对照页") in Motion Lab (`app/src/debug` only, 0 bytes in Release).
 *
 * Directly reuses production components across 4 sample groups over a pure-Compose [Canvas]
 * calibration backdrop (left solid reference blocks + right high-contrast stripes and cover
 * typography), with 4 local state toggles for rapid visual & accessibility verification.
 */
@Composable
internal fun ComponentConsistencyLabScene() {
    var isDarkMode by rememberSaveable { mutableStateOf(false) }
    var useLiveBackdrop by rememberSaveable { mutableStateOf(true) }
    var useLargeFontScale by rememberSaveable { mutableStateOf(false) }
    var showBackdropOnly by rememberSaveable { mutableStateOf(false) }

    var selectedTab by remember { mutableStateOf(AmTabDestination.LISTEN_NOW) }
    var miniIsPlaying by remember { mutableStateOf(true) }
    var detailStarred by remember { mutableStateOf(SampleAlbum.isStarred) }
    var mochiSwitchChecked by remember { mutableStateOf(true) }
    var lastAction by remember { mutableStateOf("就绪：可切换上方开关或触发组件交互") }

    val menuState = rememberAmContextMenuState()
    val calibrationBackdrop = rememberLiquidBackdrop()
    val scrollState = rememberScrollState()
    val view = LocalView.current

    val activeBackdrop: LiquidBackdrop? = if (useLiveBackdrop) calibrationBackdrop else null
    val activeGlassTier = if (useLiveBackdrop) {
        LiquidGlassTier.ULTRA_LIQUID_GLASS
    } else {
        LiquidGlassTier.FEATHER_STATIC
    }
    val localThemeMode = if (isDarkMode) AmThemeMode.DARK else AmThemeMode.LIGHT
    val baseDensity = LocalDensity.current
    val showcaseDensity = remember(baseDensity, useLargeFontScale) {
        Density(
            density = baseDensity.density,
            fontScale = if (useLargeFontScale) 1.5f else 1.0f,
        )
    }

    AppleMusicTheme(
        themeMode = localThemeMode,
        customFontFamily = AmTheme.customFontFamily,
    ) {
        val amColors = AmTheme.colors
        val bridgedM0Colors = remember(amColors) {
            AmM0Colors(
                isDark = amColors.isDark,
                brandPrimary = amColors.brandPrimary,
                brandContainer = amColors.brandContainer,
                bgCanvas = amColors.bgCanvas,
                bgGrouped = amColors.bgGroupedPrimary,
                surfaceCard = amColors.surfaceCard,
                surfaceElevated = amColors.surfaceElevated,
                labelPrimary = amColors.labelPrimary,
                labelSecondary = amColors.labelSecondary,
                labelTertiary = amColors.labelTertiary,
                separatorHairline = amColors.separatorHairline,
                cardBorder = amColors.artworkBorder,
            )
        }

        CompositionLocalProvider(
            LocalAmM0Colors provides bridgedM0Colors,
            LocalLiquidBackdrop provides activeBackdrop,
            LocalLiquidGlassTier provides activeGlassTier,
            LocalLiquidGlassPalette provides null,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ComponentConsistencyLabTags.SCENE_ROOT)
                    .background(amColors.bgGroupedPrimary),
            ) {
                // Control strip stays at base font scale so 1.5x mode never crowds out the showcase.
                ConsistencyControlStrip(
                    isDarkMode = isDarkMode,
                    useLiveBackdrop = useLiveBackdrop,
                    useLargeFontScale = useLargeFontScale,
                    showBackdropOnly = showBackdropOnly,
                    onToggleTheme = {
                        isDarkMode = !isDarkMode
                        DebugEventRecorder.log("CONSISTENCY_LAB", "Theme -> ${if (isDarkMode) "DARK" else "LIGHT"}")
                    },
                    onToggleBackdrop = {
                        useLiveBackdrop = !useLiveBackdrop
                        DebugEventRecorder.log("CONSISTENCY_LAB", "Backdrop -> ${if (useLiveBackdrop) "LIVE" else "STATIC"}")
                    },
                    onToggleFontScale = {
                        useLargeFontScale = !useLargeFontScale
                        DebugEventRecorder.log("CONSISTENCY_LAB", "FontScale -> ${if (useLargeFontScale) "1.5x" else "1.0x"}")
                    },
                    onToggleBackdropOnly = {
                        val next = !showBackdropOnly
                        if (next) {
                            menuState.dismissImmediately()
                        }
                        showBackdropOnly = next
                        DebugEventRecorder.log("CONSISTENCY_LAB", "BackdropOnly -> $next")
                    },
                )

                AmHairlineDivider()

                // Showcase + AmContextMenuHost run under local fontScale, theme, M0 bridge & backdrop.
                CompositionLocalProvider(LocalDensity provides showcaseDensity) {
                    AmContextMenuHost(
                        state = menuState,
                        isDarkSurface = isDarkMode,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        val openSongMenu: (Song, Float, Rect?, String?) -> Unit = { song, anchorY, bounds, anchorId ->
                            menuState.showSongMenu(
                                song = song,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = bounds,
                                anchorId = anchorId,
                                accentColor = amColors.brandPrimary,
                                showQueueActions = true,
                                onDownload = { lastAction = "歌曲菜单：添加离线 · ${it.title}" },
                                onToggleStar = { lastAction = "歌曲菜单：喜爱 · ${it.title}" },
                                onShare = { lastAction = "歌曲菜单：共享 · ${it.title}" },
                                onAddToPlaylist = { lastAction = "歌曲菜单：添加到播放列表" },
                                onPlayNext = { lastAction = "歌曲菜单：插播 · ${it.title}" },
                                onPlayLater = { lastAction = "歌曲菜单：随后播放 · ${it.title}" },
                                onGoToAlbum = { _, _ -> lastAction = "歌曲菜单：前往专辑" },
                                onGoToArtists = { _, _ -> lastAction = "歌曲菜单：前往艺人" },
                                onShowMediaInfo = { lastAction = "歌曲菜单：查看制作人员" },
                                onShareLyrics = { lastAction = "歌曲菜单：分享歌词" },
                            )
                        }
                        val openAlbumMenu: (Rect?, String?) -> Unit = { bounds, anchorId ->
                            val rootHeight = view.height.coerceAtLeast(1).toFloat()
                            val anchorY = if (bounds == null || bounds.isEmpty || !bounds.center.y.isFinite()) {
                                0.45f
                            } else {
                                (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                            }
                            menuState.showAlbumMenu(
                                album = SampleAlbum.copy(isStarred = detailStarred),
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = bounds,
                                anchorId = anchorId,
                                accentColor = amColors.brandPrimary,
                                onPlayNext = { lastAction = "专辑菜单：插播 · ${it.title}" },
                                onPlayLater = { lastAction = "专辑菜单：随后播放 · ${it.title}" },
                                onDownloadAlbum = { lastAction = "专辑菜单：添加离线" },
                                onToggleFavorite = {
                                    detailStarred = !detailStarred
                                    lastAction = if (detailStarred) "专辑菜单：已喜爱" else "专辑菜单：已取消喜爱"
                                },
                                onShare = { lastAction = "专辑菜单：共享" },
                                onAddToPlaylist = { lastAction = "专辑菜单：添加到播放列表" },
                            )
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            // Sibling Layer 1: Pure Compose Canvas fixed calibration backdrop
                            CalibrationBackdropCanvas(
                                isDark = isDarkMode,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(ComponentConsistencyLabTags.BACKDROP_CANVAS)
                                    .liquidGlassSource(
                                        backdrop = calibrationBackdrop,
                                        enabled = useLiveBackdrop,
                                    ),
                            )

                            // Sibling Layer 2: Foreground component showcase (hidden in backdrop-only mode)
                            if (!showBackdropOnly) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag(ComponentConsistencyLabTags.SHOWCASE_CONTENT)
                                        .verticalScroll(scrollState)
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    // Group 1: Detail floating corner controls over live/static calibration backdrop
                                    DetailCornerSampleGroup(
                                        isDarkMode = isDarkMode,
                                        detailStarred = detailStarred,
                                        backdrop = activeBackdrop,
                                        glassTier = activeGlassTier,
                                        onBackClick = { lastAction = "详情浮钮：点击返回" },
                                        onToggleStar = {
                                            detailStarred = !detailStarred
                                            lastAction = if (detailStarred) "详情浮钮：已喜爱" else "详情浮钮：取消喜爱"
                                        },
                                        onOpenMoreMenu = { bounds ->
                                            openAlbumMenu(bounds, ComponentConsistencyLabTags.DETAIL_MORE)
                                        },
                                    )

                                    // Group 2: Bottom dock shell + MiniPlayer stacked identically to production
                                    BottomChromeSampleGroup(
                                        selectedTab = selectedTab,
                                        isPlaying = miniIsPlaying,
                                        backdrop = activeBackdrop,
                                        glassTier = activeGlassTier,
                                        onSelectTab = { tab ->
                                            selectedTab = tab
                                            lastAction = "底栏切换：${tab.label}"
                                        },
                                        onTogglePlay = {
                                            miniIsPlaying = !miniIsPlaying
                                            lastAction = if (miniIsPlaying) "迷你栏：播放中" else "迷你栏：已暂停"
                                        },
                                        onNextClick = { lastAction = "迷你栏：下一曲" },
                                        onMiniClick = { lastAction = "迷你栏：点击展开播放页" },
                                    )

                                    // Group 3: Context menu triggers invoking real showSongMenu & showAlbumMenu
                                    ContextMenuSampleGroup(
                                        lastAction = lastAction,
                                        onOpenSongMenu = { bounds ->
                                            val rootHeight = view.height.coerceAtLeast(1).toFloat()
                                            val anchorY = if (bounds == null || bounds.isEmpty || !bounds.center.y.isFinite()) {
                                                0.5f
                                            } else {
                                                (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                                            }
                                            openSongMenu(SamplePlayingSong, anchorY, bounds, null)
                                        },
                                        onOpenAlbumMenu = { bounds ->
                                            openAlbumMenu(bounds, null)
                                        },
                                    )

                                    // Group 4: Album single-line + Playlist two-line track rows (normal & playing)
                                    TrackRowsSampleGroup(
                                        onRowClick = { label -> lastAction = "曲目行点击：$label" },
                                        onOpenSongMenu = openSongMenu,
                                    )

                                    // Group 5: Mochi Compose iOS 26 Day 1 live parity showcase
                                    MochiIos26SampleGroup(
                                        isDarkMode = isDarkMode,
                                        useLiveBackdrop = useLiveBackdrop,
                                        switchChecked = mochiSwitchChecked,
                                        onSwitchCheckedChange = { checked ->
                                            mochiSwitchChecked = checked
                                            lastAction = if (checked) "Mochi 开关：已开启" else "Mochi 开关：已关闭"
                                        },
                                        onFilledClick = { lastAction = "Mochi 主按钮：已点击" },
                                        onTonalClick = { lastAction = "Mochi 柔和按钮：已点击" },
                                    )

                                    Spacer(modifier = Modifier.height(12.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConsistencyControlStrip(
    isDarkMode: Boolean,
    useLiveBackdrop: Boolean,
    useLargeFontScale: Boolean,
    showBackdropOnly: Boolean,
    onToggleTheme: () -> Unit,
    onToggleBackdrop: () -> Unit,
    onToggleFontScale: () -> Unit,
    onToggleBackdropOnly: () -> Unit,
) {
    val colors = AmTheme.colors
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceCard)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ConsistencyToggleChip(
            label = if (isDarkMode) "深色" else "浅色",
            active = isDarkMode,
            stateLabel = if (isDarkMode) "深色主题" else "浅色主题",
            tag = ComponentConsistencyLabTags.CHIP_THEME,
            onClick = onToggleTheme,
        )
        ConsistencyToggleChip(
            label = if (useLiveBackdrop) "实时采样" else "静态回退",
            active = useLiveBackdrop,
            stateLabel = if (useLiveBackdrop) "实时采样 backdrop" else "静态回退 backdrop=null",
            tag = ComponentConsistencyLabTags.CHIP_BACKDROP,
            onClick = onToggleBackdrop,
        )
        ConsistencyToggleChip(
            label = if (useLargeFontScale) "字体 1.5x" else "字体 1.0x",
            active = useLargeFontScale,
            stateLabel = if (useLargeFontScale) "字体 1.5x" else "字体 1.0x",
            tag = ComponentConsistencyLabTags.CHIP_FONT_SCALE,
            onClick = onToggleFontScale,
        )
        ConsistencyToggleChip(
            label = "仅无遮挡底图",
            active = showBackdropOnly,
            stateLabel = if (showBackdropOnly) "已开启仅显示底图" else "显示前景组件",
            tag = ComponentConsistencyLabTags.CHIP_BACKDROP_ONLY,
            onClick = onToggleBackdropOnly,
        )
    }
}

@Composable
private fun ConsistencyToggleChip(
    label: String,
    active: Boolean,
    stateLabel: String,
    tag: String,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    val bgColor = if (active) colors.brandPrimary else colors.surfaceElevated
    val fgColor = if (active) colors.onBrandPrimary else colors.labelPrimary
    val borderColor = if (active) Color.Transparent else colors.artworkBorder

    Box(
        modifier = Modifier
            .testTag(tag)
            .clip(AmShapes.Pill)
            .background(bgColor, AmShapes.Pill)
            .border(0.5.dp, borderColor, AmShapes.Pill)
            .semantics {
                role = Role.Checkbox
                selected = active
                stateDescription = stateLabel
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = fgColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SectionBadge(
    title: String,
    subtitle: String,
) {
    val colors = AmTheme.colors
    val badgeShape = ContinuousRoundedRectangle(10.dp)
    Row(
        modifier = Modifier
            .clip(badgeShape)
            .background(colors.surfaceCard.copy(alpha = 0.88f), badgeShape)
            .border(0.5.dp, colors.artworkBorder, badgeShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = AmTheme.typography.caption1,
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetailCornerSampleGroup(
    isDarkMode: Boolean,
    detailStarred: Boolean,
    backdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    onBackClick: () -> Unit,
    onToggleStar: () -> Unit,
    onOpenMoreMenu: (Rect) -> Unit,
) {
    val colors = AmTheme.colors
    val detailCornerSpec = remember(isDarkMode) {
        resolveDetailCornerGlassSpec(isLightSurface = !isDarkMode)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComponentConsistencyLabTags.GROUP_DETAIL_CORNER),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionBadge(title = "1. 详情浮钮", subtitle = "左纯色对照 · 右条纹折射")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DetailCornerBackButton(
                onClick = onBackClick,
                spec = detailCornerSpec,
                iconTint = detailCornerSpec.iconTint,
                backdrop = backdrop,
                testTag = ComponentConsistencyLabTags.DETAIL_BACK,
                glassTier = glassTier,
            )
            DetailCornerActionCapsule(
                spec = detailCornerSpec,
                backdrop = backdrop,
                primaryActionContentDescription = if (detailStarred) "取消喜爱" else "喜爱",
                primaryActionTestTag = ComponentConsistencyLabTags.DETAIL_PRIMARY_ACTION,
                onPrimaryActionClick = onToggleStar,
                moreAnchorId = ComponentConsistencyLabTags.DETAIL_MORE,
                moreTestTag = ComponentConsistencyLabTags.DETAIL_MORE,
                moreIconTint = detailCornerSpec.iconTint,
                onOpenMoreMenu = onOpenMoreMenu,
                glassTier = glassTier,
            ) {
                Image(
                    painter = rememberVectorPainter(
                        if (detailStarred) DetailCornerIcons.StarFilled else DetailCornerIcons.StarOutline,
                    ),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (detailStarred) colors.brandPrimary else detailCornerSpec.iconTint,
                    ),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun BottomChromeSampleGroup(
    selectedTab: AmTabDestination,
    isPlaying: Boolean,
    backdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    onSelectTab: (AmTabDestination) -> Unit,
    onTogglePlay: () -> Unit,
    onNextClick: () -> Unit,
    onMiniClick: () -> Unit,
) {
    val miniData = remember(isPlaying) {
        MiniPlayerUiData(
            title = SamplePlayingSong.title,
            artist = SamplePlayingSong.displayArtist,
            coverRequest = null,
            isPlaying = isPlaying,
            hasNext = true,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComponentConsistencyLabTags.GROUP_BOTTOM_CHROME),
        verticalArrangement = Arrangement.spacedBy(AmTheme.spacing.bottomChromeGap),
    ) {
        SectionBadge(title = "2. 底栏壳体与迷你栏", subtitle = "4dp 模糊 + 12/24dp 折射")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ComponentConsistencyLabTags.MINI_PLAYER_SLOT),
        ) {
            MiniPlayerBar(
                state = miniData,
                onPlayPauseClick = onTogglePlay,
                onNextClick = onNextClick,
                onClick = onMiniClick,
                glassTier = glassTier,
                backdrop = backdrop,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ComponentConsistencyLabTags.TAB_BAR_SLOT),
        ) {
            AmFloatingGlassTabBar(
                selectedTab = selectedTab,
                onSelectTab = onSelectTab,
                glassTier = glassTier,
                backdrop = backdrop,
            )
        }
    }
}

@Composable
private fun ContextMenuSampleGroup(
    lastAction: String,
    onOpenSongMenu: (Rect?) -> Unit,
    onOpenAlbumMenu: (Rect?) -> Unit,
) {
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(16.dp)
    var songTriggerBounds by remember { mutableStateOf<Rect?>(null) }
    var albumTriggerBounds by remember { mutableStateOf<Rect?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComponentConsistencyLabTags.GROUP_CONTEXT_MENU),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionBadge(title = "3. 弹出菜单", subtitle = "真实 showSongMenu / showAlbumMenu")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(colors.surfaceCard.copy(alpha = 0.94f), cardShape)
                .border(0.5.dp, colors.artworkBorder, cardShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmTintedPillButton(
                    text = "歌曲菜单",
                    onClick = { onOpenSongMenu(songTriggerBounds) },
                    leadingIcon = AmIcons.MusicNote,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ComponentConsistencyLabTags.TRIGGER_SONG_MENU)
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                songTriggerBounds = coords.boundsInRoot()
                            }
                        },
                )
                AmTintedPillButton(
                    text = "专辑菜单",
                    onClick = { onOpenAlbumMenu(albumTriggerBounds) },
                    leadingIcon = AmIcons.Library,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ComponentConsistencyLabTags.TRIGGER_ALBUM_MENU)
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                albumTriggerBounds = coords.boundsInRoot()
                            }
                        },
                )
            }
            Text(
                text = lastAction,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag(ComponentConsistencyLabTags.ACTION_STATUS),
            )
        }
    }
}

@Composable
private fun TrackRowsSampleGroup(
    onRowClick: (String) -> Unit,
    onOpenSongMenu: (Song, Float, Rect?, String?) -> Unit,
) {
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(16.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComponentConsistencyLabTags.GROUP_TRACK_ROWS),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionBadge(title = "4. 曲目行对照", subtitle = "专辑单行 + 歌单双行 · 普通/播放态")

        // Card A: Album single-line track rows (Normal + Playing)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(colors.surfaceCard, cardShape)
                .border(0.5.dp, colors.artworkBorder, cardShape)
                .padding(top = 8.dp, bottom = 4.dp),
        ) {
            Text(
                text = "专辑单行曲目（含 48dp AmTrackMoreButton）",
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LabAlbumSingleLineTrackRow(
                song = SampleNormalSong,
                isCurrent = false,
                rowTag = ComponentConsistencyLabTags.ALBUM_ROW_NORMAL,
                moreTag = ComponentConsistencyLabTags.ALBUM_ROW_MORE_NORMAL,
                onPlay = { onRowClick("专辑普通态 · ${SampleNormalSong.title}") },
                onOpenMenu = { anchorY, bounds, anchorId ->
                    onOpenSongMenu(SampleNormalSong, anchorY, bounds, anchorId)
                },
            )
            AmHairlineDivider(
                startIndent = ALBUM_ROW_DIVIDER_START_INDENT,
                endIndent = ALBUM_ROW_HORIZONTAL_GUTTER,
            )
            LabAlbumSingleLineTrackRow(
                song = SamplePlayingSong,
                isCurrent = true,
                rowTag = ComponentConsistencyLabTags.ALBUM_ROW_PLAYING,
                moreTag = ComponentConsistencyLabTags.ALBUM_ROW_MORE_PLAYING,
                onPlay = { onRowClick("专辑播放态 · ${SamplePlayingSong.title}") },
                onOpenMenu = { anchorY, bounds, anchorId ->
                    onOpenSongMenu(SamplePlayingSong, anchorY, bounds, anchorId)
                },
            )
        }

        // Card B: Playlist two-line track rows (Normal + Playing)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(colors.surfaceCard, cardShape)
                .border(0.5.dp, colors.artworkBorder, cardShape)
                .padding(top = 8.dp, bottom = 4.dp),
        ) {
            Text(
                text = "歌单双行曲目（600 字重 + brandText + 均衡器）",
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LabPlaylistTwoLineTrackRow(
                song = SampleNormalSong,
                isCurrent = false,
                rowTag = ComponentConsistencyLabTags.PLAYLIST_ROW_NORMAL,
                moreTag = ComponentConsistencyLabTags.PLAYLIST_ROW_MORE_NORMAL,
                onPlay = { onRowClick("歌单普通态 · ${SampleNormalSong.title}") },
                onOpenMenu = { anchorY, bounds, anchorId ->
                    onOpenSongMenu(SampleNormalSong, anchorY, bounds, anchorId)
                },
            )
            AmHairlineDivider(startIndent = 66.dp, endIndent = 12.dp)
            LabPlaylistTwoLineTrackRow(
                song = SamplePlayingSong,
                isCurrent = true,
                rowTag = ComponentConsistencyLabTags.PLAYLIST_ROW_PLAYING,
                moreTag = ComponentConsistencyLabTags.PLAYLIST_ROW_MORE_PLAYING,
                onPlay = { onRowClick("歌单播放态 · ${SamplePlayingSong.title}") },
                onOpenMenu = { anchorY, bounds, anchorId ->
                    onOpenSongMenu(SamplePlayingSong, anchorY, bounds, anchorId)
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LabAlbumSingleLineTrackRow(
    song: Song,
    isCurrent: Boolean,
    rowTag: String,
    moreTag: String,
    onPlay: () -> Unit,
    onOpenMenu: (Float, Rect?, String?) -> Unit,
) {
    val colors = AmTheme.colors
    val view = LocalView.current
    var centerYFraction by remember { mutableFloatStateOf(0.5f) }
    var rowBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ALBUM_ROW_MIN_HEIGHT)
            .testTag(rowTag)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val bounds = coords.boundsInRoot()
                    rowBoundsInRoot = bounds
                    val rootHeight = view.height.coerceAtLeast(1).toFloat()
                    val centerY = bounds.top + bounds.height * 0.5f
                    centerYFraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = ALBUM_ROW_MIN_HEIGHT)
                .clip(AmShapes.SearchField)
                .combinedClickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onPlay,
                    onLongClick = { onOpenMenu(centerYFraction, rowBoundsInRoot, null) },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.width(ALBUM_ROW_HORIZONTAL_GUTTER),
                contentAlignment = Alignment.Center,
            ) {
                if (song.isStarred) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(colors.labelSecondary, CircleShape),
                    )
                }
            }

            Box(
                modifier = Modifier.width(ALBUM_ROW_NUMBER_SLOT_WIDTH),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(
                        isPlaying = true,
                        barColor = colors.brandText,
                    )
                } else {
                    Text(
                        text = (song.trackNumber ?: 1).toString(),
                        style = AmTheme.typography.body.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal,
                        ).tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Spacer(modifier = Modifier.width(ALBUM_ROW_NUMBER_TITLE_GAP))

            Text(
                text = song.title,
                style = AmTheme.typography.body.copy(
                    fontSize = 16.sp,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (isCurrent) colors.brandText else colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        AmTrackMoreButton(
            tint = colors.labelSecondary,
            anchorId = moreTag,
            testTag = moreTag,
            onOpenMenu = { anchorY, bounds ->
                onOpenMenu(anchorY, bounds, moreTag)
            },
            modifier = Modifier.padding(end = ALBUM_ROW_MORE_END_PADDING),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LabPlaylistTwoLineTrackRow(
    song: Song,
    isCurrent: Boolean,
    rowTag: String,
    moreTag: String,
    onPlay: () -> Unit,
    onOpenMenu: (Float, Rect?, String?) -> Unit,
) {
    val colors = AmTheme.colors
    val view = LocalView.current
    var centerYFraction by remember { mutableFloatStateOf(0.5f) }
    var rowBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(rowTag)
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val bounds = coords.boundsInRoot()
                    rowBoundsInRoot = bounds
                    val rootHeight = view.height.coerceAtLeast(1).toFloat()
                    val centerY = bounds.top + bounds.height * 0.5f
                    centerYFraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(AmShapes.SearchField)
                .combinedClickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onPlay,
                    onLongClick = { onOpenMenu(centerYFraction, rowBoundsInRoot, null) },
                )
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AmCoverArtwork(
                request = null,
                contentDescription = song.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier.size(44.dp),
                placeholderContent = {
                    Image(
                        painter = rememberVectorPainter(AmIcons.MusicNote),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (isCurrent) colors.brandText else colors.labelSecondary,
                        ),
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = AmTheme.typography.body.copy(
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (isCurrent) colors.brandText else colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.displayArtist,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isCurrent) {
                AmNowPlayingEqualizerBars(
                    isPlaying = true,
                    barColor = colors.brandText,
                )
            }
        }

        AmTrackMoreButton(
            tint = colors.labelSecondary,
            anchorId = moreTag,
            testTag = moreTag,
            onOpenMenu = { anchorY, bounds ->
                onOpenMenu(anchorY, bounds, moreTag)
            },
        )
    }
}

/**
 * Pure Compose [Canvas] fixed calibration backdrop:
 * - Left half: solid light/dark theme reference blocks for fill & text contrast inspection.
 * - Right half: high-contrast fine stripes, chromatic bands, and simulated cover typography
 *   so `4.dp` blur spread and edge lens refraction remain immediately legible.
 */
@Composable
private fun CalibrationBackdropCanvas(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val coverLines = remember(textMeasurer, isDark, density) {
        val ink = if (isDark) Color(0xFFF5F5FA) else Color(0xFF101016)
        val specs = listOf(
            "WEILOX" to TextStyle(color = ink, fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 1.2.sp),
            "4.dp GLASS" to TextStyle(color = ink, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold),
            "REFRACT 12/24" to TextStyle(color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            "HI-RES 96kHz" to TextStyle(color = ink, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold),
        )
        specs.map { (text, style) ->
            textMeasurer.measure(
                text = text,
                style = style,
                maxLines = 1,
                softWrap = false,
            )
        }
    }

    val leftBandColors = remember(isDark) {
        if (isDark) {
            listOf(AmDarkColors.bgCanvas, AmDarkColors.surfaceCard, AmDarkColors.surfaceElevated)
        } else {
            listOf(AmLightColors.bgCanvas, AmLightColors.bgGroupedPrimary, Color(0xFFE5E5EA))
        }
    }
    val rightBaseColor = if (isDark) Color(0xFF101018) else Color(0xFFF4F4FA)
    val stripeColor = if (isDark) Color.White.copy(alpha = 0.24f) else Color(0xFF111118).copy(alpha = 0.22f)
    val gridColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.14f)
    val accentBands = remember(isDark) {
        val alpha = if (isDark) 0.56f else 0.42f
        listOf(
            Color(0xFFFA233B).copy(alpha = alpha),
            Color(0xFF0A84FF).copy(alpha = alpha),
            Color(0xFFFF9F0A).copy(alpha = alpha),
            Color(0xFF30D158).copy(alpha = alpha),
        )
    }
    val splitLineColor = if (isDark) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.20f)

    Canvas(modifier = modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val halfW = size.width * 0.5f

        // Left half: fixed solid reference blocks matching active theme
        val leftBandHeight = size.height / leftBandColors.size
        leftBandColors.forEachIndexed { index, bandColor ->
            drawRect(
                color = bandColor,
                topLeft = Offset(0f, index * leftBandHeight),
                size = Size(halfW, leftBandHeight + 1f),
            )
        }

        // Right half: chromatic cover bands + high-contrast fine stripes + cover typography
        clipRect(left = halfW, top = 0f, right = size.width, bottom = size.height) {
            drawRect(
                color = rightBaseColor,
                topLeft = Offset(halfW, 0f),
                size = Size(size.width - halfW, size.height),
            )

            val accentBandH = size.height / accentBands.size
            accentBands.forEachIndexed { index, bandColor ->
                drawRect(
                    color = bandColor,
                    topLeft = Offset(halfW, index * accentBandH),
                    size = Size(size.width - halfW, accentBandH + 1f),
                )
            }

            // High-contrast vertical fine stripes (6dp pitch, 2dp width)
            val pitchPx = 6.dp.toPx().coerceAtLeast(2f)
            val stripeWidthPx = 2.dp.toPx().coerceAtLeast(1f)
            var x = halfW
            while (x < size.width) {
                drawRect(
                    color = stripeColor,
                    topLeft = Offset(x, 0f),
                    size = Size(stripeWidthPx, size.height),
                )
                x += pitchPx
            }

            // Periodic horizontal calibration hairlines (24dp spacing)
            val rowPitchPx = 24.dp.toPx().coerceAtLeast(6f)
            val hairlinePx = 1.dp.toPx().coerceAtLeast(1f)
            var y = 0f
            while (y < size.height) {
                drawRect(
                    color = gridColor,
                    topLeft = Offset(halfW, y),
                    size = Size(size.width - halfW, hairlinePx),
                )
                y += rowPitchPx
            }

            // Simulated cover artwork typography across the 4 vertical bands
            val insetX = halfW + 10.dp.toPx()
            val slotHeight = size.height / coverLines.size
            coverLines.forEachIndexed { index, layoutResult ->
                val textY = index * slotHeight + ((slotHeight - layoutResult.size.height) * 0.5f).coerceAtLeast(4f)
                drawText(
                    textLayoutResult = layoutResult,
                    topLeft = Offset(insetX, textY),
                )
            }
        }

        // Center calibration divider line
        drawLine(
            color = splitLineColor,
            start = Offset(halfW, 0f),
            end = Offset(halfW, size.height),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

@Composable
private fun MochiIos26SampleGroup(
    isDarkMode: Boolean,
    useLiveBackdrop: Boolean,
    switchChecked: Boolean,
    onSwitchCheckedChange: (Boolean) -> Unit,
    onFilledClick: () -> Unit,
    onTonalClick: () -> Unit,
) {
    val colors = AmTheme.colors
    val cardShape = remember { MochiRoundedRectangle(26.dp) }
    val glassPreviewShape = remember { MochiRoundedRectangle(20.dp) }
    val mochiBackdrop = rememberMochiBackdrop(background = colors.surfaceCard)
    val glassInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ComponentConsistencyLabTags.GROUP_MOCHI_IOS26),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionBadge(title = "5. Mochi iOS 26 样品", subtitle = "WeiloMochiSwitch · Button · Glass")

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(colors.surfaceCard.copy(alpha = 0.94f), cardShape)
                .border(0.5.dp, colors.artworkBorder, cardShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Settings,
                        selected = switchChecked,
                        tint = colors.brandPrimary,
                        size = 20.dp,
                    )
                    Text(
                        text = if (switchChecked) "Mochi iOS 26 开关 · 开" else "Mochi iOS 26 开关 · 关",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelPrimary,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WeiloMochiActivityIndicator(size = 18.dp)
                    WeiloMochiSwitch(
                        checked = switchChecked,
                        onCheckedChange = onSwitchCheckedChange,
                        modifier = Modifier.testTag(ComponentConsistencyLabTags.MOCHI_SWITCH),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeiloMochiButton(
                    onClick = onFilledClick,
                    style = MochiButtonStyle.Filled,
                    yieldToScroll = true,
                    hapticOnClick = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ComponentConsistencyLabTags.MOCHI_BUTTON_FILLED),
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Star,
                        selected = true,
                        tint = colors.onBrandPrimary,
                        size = 18.dp,
                    )
                    Text(
                        text = "品牌主钮",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onBrandPrimary,
                        maxLines = 1,
                    )
                }

                WeiloMochiButton(
                    onClick = onTonalClick,
                    style = MochiButtonStyle.Tonal,
                    yieldToScroll = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag(ComponentConsistencyLabTags.MOCHI_BUTTON_TONAL),
                ) {
                    Text(
                        text = "柔和胶囊",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelPrimary,
                        maxLines = 1,
                    )
                }
            }

            // Isolated local backdrop source so MochiGlassSurface never double-records the full-screen Layer-0 backdrop.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(glassPreviewShape),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .mochiBackdropSource(if (useLiveBackdrop) mochiBackdrop else null),
                ) {
                    val bands = if (isDarkMode) {
                        listOf(
                            Color(0xFFFA233B),
                            Color(0xFF1F2B4D),
                            Color(0xFF0A84FF),
                            Color(0xFF30D158),
                        )
                    } else {
                        listOf(
                            Color(0xFFFF6B81),
                            Color(0xFF64D2FF),
                            Color(0xFFFFD60A),
                            Color(0xFF34C759),
                        )
                    }
                    val bandW = size.width / bands.size
                    bands.forEachIndexed { index, color ->
                        drawRect(
                            color = color,
                            topLeft = Offset(index * bandW, 0f),
                            size = Size(bandW + 1f, size.height),
                        )
                    }
                }

                MochiGlassSurface(
                    modifier = Modifier
                        .testTag(ComponentConsistencyLabTags.MOCHI_GLASS_SURFACE)
                        .padding(horizontal = 12.dp),
                    material = MochiGlassDefaults.Regular,
                    backdrop = if (useLiveBackdrop) mochiBackdrop else null,
                    cornerRadius = null,
                    interactionSource = glassInteraction,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Palette,
                            selected = true,
                            tint = colors.brandPrimary,
                            size = 18.dp,
                        )
                        Text(
                            text = if (useLiveBackdrop) "MochiGlassSurface · 实时折射" else "MochiGlassSurface · 静态降级",
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
