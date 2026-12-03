package com.amplayer.navidrome.debug.motionlab

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHeader
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.DefaultContextMenuTransition
import com.amplayer.navidrome.core.contextmenu.LocalContextMenuTransition
import com.amplayer.navidrome.core.designsystem.components.AmElasticSlider
import com.amplayer.navidrome.core.designsystem.components.AmFloatingGlassTabBar
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.lyrics.ui.AppleMusicLyricsView
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun MotionLabSceneStage(sceneIndex: Int) {
    when (sceneIndex) {
        0 -> TabLensLabScene()
        1 -> SharedCoverMorphLabScene()
        2 -> ParallaxNavLabScene()
        3 -> ContextMenuLabScene()
        4 -> ElasticSliderLabScene()
        5 -> LiveLyricsLabScene()
        6 -> ComponentConsistencyLabScene()
        else -> LiveLyricsLabScene()
    }
}

@Composable
private fun TabLensLabScene() {
    val liquidBackdrop = rememberLiquidBackdrop()
    var selectedTab by remember { mutableStateOf(AmTabDestination.LISTEN_NOW) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_tab_lens_scene"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(liquidBackdrop)
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF311B3F), Color(0xFF1A2540), Color(0xFF141418))),
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("底栏液态玻璃滑块场景", style = AmTheme.typography.title3, color = Color.White)
            Text(
                text = "当前选中：${selectedTab.label}（点击切换或在左胶囊上按住左右拖拽体验跟手滑块与弹性拉伸）",
                style = AmTheme.typography.subhead,
                color = Color(0xCCFFFFFF),
            )
        }
        AmFloatingGlassTabBar(
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
            backdrop = liquidBackdrop,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 14.dp, vertical = 18.dp),
        )
    }
}

@Composable
private fun SharedCoverMorphLabScene() {
    val motionConfig = LocalAmMotionConfig.current
    val scope = rememberCoroutineScope()
    val anim = remember { Animatable(0f) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_cover_morph_scene")
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("封面焦点共享形变", style = AmTheme.typography.title3, color = Color.White)
            Text(
                text = if (anim.value > 0.5f) "收起" else "展开",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(Color(0xFFFA233B), AmShapes.Pill)
                    .clickable {
                        scope.launch {
                            if (anim.value > 0.5f) {
                                anim.animateTo(0f, motionConfig.sheetCollapseSpring())
                            } else {
                                anim.animateTo(1f, motionConfig.sheetExpandSpring())
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(210.dp)
                    .graphicsLayer {
                        val p = anim.value
                        val s = lerp(0.24f, 1f, p)
                        scaleX = s
                        scaleY = s
                        translationX = lerp(-115.dp.toPx(), 0f, p)
                        translationY = lerp(120.dp.toPx(), -10.dp.toPx(), p)
                        shape = ContinuousRoundedRectangle(lerp(6f, 14f, p).dp)
                        clip = true
                    }
                    .background(
                        Brush.linearGradient(listOf(Color(0xFFFA233B), Color(0xFF5856D6), Color(0xFF30B0C7))),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text("♫", fontSize = 54.sp, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }

        Column {
            Text(
                text = String.format(Locale.US, "手动拖拉进度：%.2f", anim.value),
                style = AmTheme.typography.caption1.tabularNumbers,
                color = Color(0xCCFFFFFF),
            )
            Slider(
                value = anim.value,
                onValueChange = { v -> scope.launch { anim.snapTo(v) } },
                valueRange = 0f..1f,
            )
        }
    }
}

@Composable
private fun ParallaxNavLabScene() {
    var depth by remember { mutableIntStateOf(0) }
    var forward by remember { mutableStateOf(true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_parallax_scene"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "推入详情 ›",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(Color(0xFFFA233B), AmShapes.Pill)
                    .clickable {
                        forward = true
                        depth += 1
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
            Text(
                text = "‹ 弹出返回",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(Color(0x28FFFFFF), AmShapes.Pill)
                    .clickable(enabled = depth > 0) {
                        forward = false
                        depth = (depth - 1).coerceAtLeast(0)
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
        IosParallaxNavHost(
            targetState = depth,
            isRootSwitch = false,
            isForward = forward,
            modifier = Modifier.weight(1f),
        ) { level ->
            val bg = when (level % 3) {
                0 -> Color(0xFF1B2438)
                1 -> Color(0xFF3A1A2C)
                else -> Color(0xFF16332B)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bg)
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "页面层级 #$level",
                    style = AmTheme.typography.title1,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun ContextMenuLabScene() {
    val menuState = rememberAmContextMenuState()
    val labBackdrop = rememberLiquidBackdrop()
    var useJellyBloom by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf<Rect?>(null) }
    val activeTransition = remember(useJellyBloom) {
        if (useJellyBloom) JellyBloomOverlayTransition() else DefaultContextMenuTransition
    }

    CompositionLocalProvider(
        LocalLiquidBackdrop provides labBackdrop,
        LocalContextMenuTransition provides activeTransition,
    ) {
        AmContextMenuHost(state = menuState, isDarkSurface = true) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("motion_lab_context_menu_scene")
                    .liquidGlassSource(labBackdrop)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xFF3E2252), Color(0xFF1F2B47), Color(0xFF141418)),
                        ),
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(false to "默认转场", true to "果冻散开 (JellyBloom)").forEach { (isBloom, label) ->
                        val selected = useJellyBloom == isBloom
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.Black else Color.White,
                            modifier = Modifier
                                .clip(AmShapes.Pill)
                                .background(
                                    if (selected) Color.White else Color(0x28FFFFFF),
                                    AmShapes.Pill,
                                )
                                .clickable { useJellyBloom = isBloom }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }

                // Anchored top-right more trigger mirroring Album Detail
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 56.dp, end = 18.dp)
                        .onGloballyPositioned { anchorBounds = it.boundsInRoot() }
                        .clip(AmShapes.Pill)
                        .background(Color(0x33FFFFFF), AmShapes.Pill)
                        .semantics {
                            role = Role.Button
                            contentDescription = "更多"
                        }
                        .clickable {
                            menuState.show(
                                header = AmContextMenuHeader(title = "Echoes of Glass", subtitle = "Aurora & Noctis"),
                                quickActions = persistentListOf(
                                    AmContextMenuAction("next", "下一首", AmIcons.Play),
                                    AmContextMenuAction("star", "喜爱", AmIcons.StarOutline),
                                    AmContextMenuAction("info", "详情", AmIcons.InfoCircle),
                                ),
                                actions = persistentListOf(
                                    AmContextMenuAction("later", "最后播放", AmIcons.SkipNext),
                                    AmContextMenuAction("album", "转到专辑", AmIcons.Library),
                                ),
                                anchorBoundsInRoot = anchorBounds,
                                isDarkSurface = true,
                                backdrop = labBackdrop,
                                onAction = {},
                            )
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.MoreHorizontal),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(19.dp),
                    )
                }

                Text(
                    text = "点击弹出 iOS 26 毛玻璃菜单",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(AmShapes.Pill)
                        .background(Color(0xFFFA233B), AmShapes.Pill)
                        .clickable {
                            menuState.show(
                                header = AmContextMenuHeader(title = "Echoes of Glass", subtitle = "Aurora & Noctis"),
                                quickActions = persistentListOf(
                                    AmContextMenuAction("next", "下一首", AmIcons.Play),
                                    AmContextMenuAction("star", "喜爱", AmIcons.StarOutline),
                                    AmContextMenuAction("info", "详情", AmIcons.InfoCircle),
                                ),
                                actions = persistentListOf(
                                    AmContextMenuAction("later", "最后播放", AmIcons.SkipNext),
                                    AmContextMenuAction("album", "转到专辑", AmIcons.Library),
                                ),
                                isDarkSurface = true,
                                backdrop = labBackdrop,
                                onAction = {},
                            )
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun ElasticSliderLabScene() {
    var progress by remember { mutableFloatStateOf(0.42f) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_elastic_slider_scene")
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("弹性增粗 + 橡皮筋过拉滑块", style = AmTheme.typography.title3, color = Color.White)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "按住左右拖动并拉过 0% 或 100% 边界感受橡皮筋拉伸与触觉反馈",
            style = AmTheme.typography.caption1,
            color = Color(0xB3FFFFFF),
        )
        Spacer(modifier = Modifier.height(24.dp))
        AmElasticSlider(
            value = { progress },
            onValueChange = { progress = it },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = String.format(Locale.US, "%.1f%%", progress * 100f),
            style = AmTheme.typography.headline.tabularNumbers,
            color = Color.White,
        )
    }
}

@Composable
private fun LiveLyricsLabScene() {
    var isPlaying by remember { mutableStateOf(true) }
    var positionMs by remember { mutableLongStateOf(2_000L) }
    var showTranslation by remember { mutableStateOf(true) }
    var userOffsetMs by remember { mutableLongStateOf(0L) }

    val demoTrack = remember {
        LyricsTrack(
            songId = "demo",
            serverId = ServerId("lab"),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
            lines = persistentListOf(
                LyricLine(startTimeMs = 0L, endTimeMs = 6_000L, text = ""),
                LyricLine(
                    startTimeMs = 6_000L,
                    endTimeMs = 10_000L,
                    text = "Starlight falls across the glass",
                    translation = "星光洒落在玻璃幕墙",
                    voiceAgent = VoiceAgent.PRIMARY,
                    words = persistentListOf(
                        LyricWord(text = "Starlight ", startTimeMs = 6_000L, endTimeMs = 7_200L),
                        LyricWord(text = "falls ", startTimeMs = 7_200L, endTimeMs = 8_200L),
                        LyricWord(text = "across ", startTimeMs = 8_200L, endTimeMs = 9_000L),
                        LyricWord(text = "the glass", startTimeMs = 9_000L, endTimeMs = 10_000L),
                    ),
                ),
                LyricLine(
                    startTimeMs = 10_400L,
                    endTimeMs = 15_000L,
                    text = "Floating softly through the night",
                    translation = "在静谧夜色中缓缓飘荡",
                    voiceAgent = VoiceAgent.SECONDARY,
                    words = persistentListOf(
                        LyricWord(text = "Floating ", startTimeMs = 10_400L, endTimeMs = 11_800L),
                        LyricWord(text = "softly ", startTimeMs = 11_800L, endTimeMs = 13_200L),
                        LyricWord(text = "through the night", startTimeMs = 13_200L, endTimeMs = 15_000L),
                    ),
                ),
            ),
        )
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            delay(50L)
            positionMs = (positionMs + 50L) % 16_000L
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_lyrics_scene"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isPlaying) "暂停演示" else "播放演示",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(AmShapes.Pill)
                    .background(Color(0xFFFA233B), AmShapes.Pill)
                    .clickable { isPlaying = !isPlaying }
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
            Text(
                text = String.format(Locale.US, "%.1fs / 16.0s", positionMs / 1000f),
                style = AmTheme.typography.caption1.tabularNumbers,
                color = Color(0xCCFFFFFF),
            )
        }
        AppleMusicLyricsView(
            track = demoTrack,
            isLoading = false,
            isPlaying = isPlaying,
            positionProvider = { positionMs },
            showTranslation = showTranslation,
            showRomanization = false,
            userOffsetMs = userOffsetMs,
            onSeekTo = { positionMs = it },
            onToggleTranslation = { showTranslation = !showTranslation },
            onToggleRomanization = {},
            onAdjustOffsetMs = { userOffsetMs = (userOffsetMs + it).coerceIn(-2000L, 2000L) },
            onResetOffsetMs = { userOffsetMs = 0L },
            onOpenShareSheet = {},
            modifier = Modifier.weight(1f),
        )
    }
}
