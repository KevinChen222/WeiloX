package com.amplayer.navidrome.debug.motionlab

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.debug.DebugEventRecorder
import java.util.Locale

internal const val COMPONENT_CONSISTENCY_SCENE_INDEX: Int = 6

private val LabScenes = listOf(
    "1. 底栏液态滑块",
    "2. 封面共享形变",
    "3. 视差推入返回",
    "4. 长按毛玻璃菜单",
    "5. 弹性橡皮筋滑块",
    "6. 逐字歌词间奏",
    "7. 组件一致性",
)

private val SpeedOptions = listOf(
    0.25f to "0.25x",
    0.5f to "0.5x",
    1.0f to "1.0x",
)

/**
 * Debug-only interactive Motion Lab (debug source set only, 0 bytes in Release).
 *
 * Isolates all 6 core Apple Music motion physics scenes with live slow-motion scaling
 * (`0.25x / 0.5x / 1.0x`) and real-time Stiffness / Damping sliders driving [LocalAmMotionConfig],
 * plus Scene 7 ([ComponentConsistencyLabScene]) for side-by-side optical & layout verification.
 */
@Composable
internal fun MotionLabScreen(
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)

    var selectedScene by rememberSaveable { mutableIntStateOf(0) }
    var config by remember { mutableStateOf(AmMotionConfig.Default) }

    val activeStiffness = when (selectedScene) {
        0 -> config.tabLensStiffness
        1 -> config.sheetExpandStiffness
        2 -> config.pagePushStiffness
        3 -> config.contextMenuStiffness
        else -> config.artworkBreathPlayStiffness
    }
    val activeDamping = when (selectedScene) {
        0 -> config.tabLensDamping
        1 -> config.sheetExpandDamping
        2 -> config.pagePushDamping
        3 -> config.contextMenuDamping
        else -> config.artworkBreathPlayDamping
    }

    fun updateScenePhysics(stiffness: Float? = null, damping: Float? = null) {
        config = when (selectedScene) {
            0 -> config.copy(
                tabLensStiffness = stiffness ?: config.tabLensStiffness,
                tabLensDamping = damping ?: config.tabLensDamping,
            )
            1 -> config.copy(
                sheetExpandStiffness = stiffness ?: config.sheetExpandStiffness,
                sheetExpandDamping = damping ?: config.sheetExpandDamping,
                sheetCollapseStiffness = stiffness ?: config.sheetCollapseStiffness,
                sheetCollapseDamping = damping ?: config.sheetCollapseDamping,
            )
            2 -> config.copy(
                pagePushStiffness = stiffness ?: config.pagePushStiffness,
                pagePushDamping = damping ?: config.pagePushDamping,
            )
            3 -> config.copy(
                contextMenuStiffness = stiffness ?: config.contextMenuStiffness,
                contextMenuDamping = damping ?: config.contextMenuDamping,
            )
            else -> config.copy(
                artworkBreathPlayStiffness = stiffness ?: config.artworkBreathPlayStiffness,
                artworkBreathPlayDamping = damping ?: config.artworkBreathPlayDamping,
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("motion_lab_screen")
            .background(Color(0xFF0E0E12))
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "动效实验室 · Motion Lab",
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
                Text(
                    text = "独立场景慢放与弹簧热调（Debug 专用）",
                    style = AmTheme.typography.caption1,
                    color = Color(0x99EBEBF5),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "重置",
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = Color(0xCCFFFFFF),
                    modifier = Modifier
                        .clip(AmShapes.Pill)
                        .background(Color(0x22FFFFFF), AmShapes.Pill)
                        .clickable {
                            config = AmMotionConfig.Default
                            DebugEventRecorder.log("MOTION_LAB", "Reset AmMotionConfig")
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Text(
                    text = "关闭",
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier
                        .testTag("motion_lab_close")
                        .clip(AmShapes.Pill)
                        .background(Color(0xFFFA233B), AmShapes.Pill)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // Slow-motion speed pills + Stiffness / Damping tuners (collapsed on Scene 7 for clean viewport)
        if (selectedScene != COMPONENT_CONSISTENCY_SCENE_INDEX) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("motion_lab_physics_tuner")
                    .padding(horizontal = 16.dp)
                    .clip(AmShapes.ContextMenu)
                    .background(Color(0xFF18181E), AmShapes.ContextMenu)
                    .border(0.5.dp, Color(0x28FFFFFF), AmShapes.ContextMenu)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "慢放倍率",
                        style = AmTheme.typography.caption1,
                        color = Color(0xCCFFFFFF),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SpeedOptions.forEach { (factor, label) ->
                            val selected = config.slowMotionFactor == factor
                            val tag = "motion_lab_speed_${(factor * 100).toInt()}"
                            Text(
                                text = label,
                                style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) Color.Black else Color.White,
                                modifier = Modifier
                                    .testTag(tag)
                                    .clip(AmShapes.Pill)
                                    .background(
                                        if (selected) Color.White else Color(0x22FFFFFF),
                                        AmShapes.Pill,
                                    )
                                    .clickable {
                                        config = config.copy(slowMotionFactor = factor)
                                        DebugEventRecorder.log("MOTION_LAB", "SlowMotion -> $label")
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "K=%3.0f", activeStiffness),
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = Color(0xFFFB5C74),
                    )
                    Slider(
                        value = activeStiffness.coerceIn(60f, 600f),
                        onValueChange = { updateScenePhysics(stiffness = it) },
                        valueRange = 60f..600f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFFFA233B),
                            activeTrackColor = Color(0xFFFA233B),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp),
                    )
                    Text(
                        text = String.format(Locale.US, "ζ=%.2f", activeDamping),
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = Color(0xFF64D2FF),
                    )
                    Slider(
                        value = activeDamping.coerceIn(0.45f, 1.20f),
                        onValueChange = { updateScenePhysics(damping = it) },
                        valueRange = 0.45f..1.20f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF64D2FF),
                            activeTrackColor = Color(0xFF64D2FF),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        // Scene selector pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LabScenes.forEachIndexed { index, title ->
                val selected = index == selectedScene
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) Color.White else Color(0xB3FFFFFF),
                    modifier = Modifier
                        .testTag("motion_lab_scene_$index")
                        .clip(AmShapes.Pill)
                        .background(
                            if (selected) Color(0xFFFA233B) else Color(0x1FFFFFFF),
                            AmShapes.Pill,
                        )
                        .clickable {
                            selectedScene = index
                            DebugEventRecorder.log("MOTION_LAB", "Scene -> $title")
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Live isolated sandbox stage bound to tuned LocalAmMotionConfig, LocalJellyTimeScale & LocalLiquidGlassEnvironment
        val baseGlassEnv = LocalLiquidGlassEnvironment.current
        CompositionLocalProvider(
            LocalAmMotionConfig provides config,
            LocalJellyTimeScale provides config.slowMotionFactor,
            LocalLiquidGlassEnvironment provides baseGlassEnv.copy(
                motionTimeScale = config.slowMotionFactor,
            ),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 14.dp)
                    .clip(AmShapes.ContextMenu)
                    .background(Color(0xFF141418), AmShapes.ContextMenu)
                    .border(0.5.dp, Color(0x28FFFFFF), AmShapes.ContextMenu),
            ) {
                MotionLabSceneStage(sceneIndex = selectedScene)
            }
        }
    }
}
