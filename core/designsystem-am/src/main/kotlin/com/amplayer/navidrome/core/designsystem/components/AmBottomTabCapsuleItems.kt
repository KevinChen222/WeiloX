package com.amplayer.navidrome.core.designsystem.components

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import ui.feice.mochi.effect.content.mochiBounce

/**
 * Resolves the adaptive translucent glass tint shared by the split bottom dock capsules,
 * circular dock buttons, and floating MiniPlayer so all bottom chrome surfaces respond in
 * lockstep to real behind-dock luminance (`backdropDarkness`) and dynamic artwork palettes.
 *
 * On API 33+ ([ResolvedGlassEngine.LIQUID_GLASS_BACKDROP]), keeps the SrcOver veil de-fogged
 * (`0.00–0.10f` neutral, `0.10–0.16f` artwork-infused) because the fused AGSL face matrix handles
 * tonal separation; on API 29-32 / static fallback, preserves Glasmio's opaque-frosted fallback
 * (`#F8F8FA @ 0.64f` Light / `#1C1C1E @ 0.54f` Dark / `#121216 @ 0.62f` OLED).
 */
fun resolveDockGlassTint(
    isDarkSurface: Boolean,
    glassTintBar: Color,
    engine: ResolvedGlassEngine,
    isMiniPlayer: Boolean = false,
    palette: LiquidGlassPalette? = null,
    backdropDarkness: Float? = null,
    isOled: Boolean = false,
    glassTier: LiquidGlassTier = LiquidGlassTier.Default,
): Color {
    val role = if (isMiniPlayer) GlassSurfaceRole.MINI_PLAYER else GlassSurfaceRole.BOTTOM_DOCK
    val dynamicTokens = DynamicGlassTint.resolve(
        role = role,
        palette = palette,
        isDarkSurface = isDarkSurface,
    )
    if (engine != ResolvedGlassEngine.LIQUID_GLASS_BACKDROP) {
        val fallbackBase = DynamicGlassTint.resolveStaticFallbackFill(
            isDarkSurface = isDarkSurface,
            isOled = isOled,
        )
        return if (palette != null) {
            lerpColor(fallbackBase, dynamicTokens.primaryFill.copy(alpha = fallbackBase.alpha), 0.30f)
        } else {
            fallbackBase
        }
    }
    val baseFill = dynamicTokens.primaryFill
    if (backdropDarkness == null || !backdropDarkness.isFinite()) {
        return baseFill
    }
    val rawDarkness = backdropDarkness.coerceIn(0f, 1f)
    val isTinted = glassTier.isTintedStyle()
    if (palette == null) {
        return if (isDarkSurface) {
            if (isTinted) {
                val overBright = Color(0xFF0E0E12).copy(alpha = if (isMiniPlayer) 0.44f else 0.40f)
                val overDark = Color(0xFF18181C).copy(alpha = if (isMiniPlayer) 0.24f else 0.20f)
                lerpColor(overBright, overDark, rawDarkness)
            } else {
                val overBright = Color(0xFF101014).copy(alpha = if (isMiniPlayer) 0.22f else 0.18f)
                val overDark = Color(0xFF1C1C1E).copy(alpha = if (isMiniPlayer) 0.06f else 0.04f)
                lerpColor(overBright, overDark, rawDarkness)
            }
        } else {
            if (isTinted) {
                val overBright = Color(0xFFFAFAFC).copy(alpha = if (isMiniPlayer) 0.34f else 0.30f)
                val overDark = Color(0xFFF7F7FA).copy(alpha = if (isMiniPlayer) 0.40f else 0.36f)
                lerpColor(overBright, overDark, rawDarkness)
            } else {
                val overBright = Color(0xFFFEFEFE).copy(alpha = if (isMiniPlayer) 0.10f else 0.08f)
                val overDark = Color(0xFFFAFAFC).copy(alpha = if (isMiniPlayer) 0.18f else 0.16f)
                lerpColor(overBright, overDark, rawDarkness)
            }
        }
    }
    val deltaAlpha = if (isDarkSurface) {
        if (isTinted) {
            lerp(0.24f, 0.12f, rawDarkness)
        } else {
            lerp(0.10f, 0.02f, rawDarkness)
        }
    } else {
        if (isTinted) {
            lerp(0.14f, 0.24f, rawDarkness)
        } else {
            lerp(0.00f, 0.06f, rawDarkness)
        }
    }
    val minAlpha = if (isDarkSurface) {
        if (isTinted) 0.22f else 0.08f
    } else {
        if (isTinted) 0.24f else 0.08f
    }
    val maxAlpha = if (isDarkSurface) {
        if (isTinted) 0.46f else 0.24f
    } else {
        if (isTinted) 0.42f else 0.22f
    }
    return baseFill.copy(alpha = (baseFill.alpha + deltaAlpha).coerceIn(minAlpha, maxAlpha))
}

fun resolveDockGlassTint(
    colors: AmColors,
    engine: ResolvedGlassEngine,
    isMiniPlayer: Boolean = false,
    palette: LiquidGlassPalette? = null,
    backdropDarkness: Float? = null,
    glassTier: LiquidGlassTier = LiquidGlassTier.Default,
): Color = resolveDockGlassTint(
    isDarkSurface = colors.isDark,
    glassTintBar = colors.glassTintBar,
    engine = engine,
    isMiniPlayer = isMiniPlayer,
    palette = palette,
    backdropDarkness = backdropDarkness,
    isOled = colors.isOled,
    glassTier = glassTier,
)

@Composable
internal fun AmCircularGlassTabButton(
    destination: AmTabDestination,
    selected: Boolean,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdropDarkness: Float? = null,
    iconSize: Dp = DOCK_SEARCH_ICON_EXPANDED_SIZE_DP.dp,
    canSampleBackdrop: (() -> Boolean)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
) {
    val colors = AmTheme.colors
    val motion = LocalAmMotionConfig.current
    val icon = destinationIcon(destination)
    val readDarkness = { backdropDarknessProvider?.invoke() ?: backdropDarkness }
    val readForeground = rememberDockAdaptiveForeground(readDarkness)
    val circleSelectionWeightState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "am_circle_tab_selection_weight",
    )
    val animatedTint = ColorProducer {
        resolveTabItemForegroundColor(
            unselectedInk = readForeground().primaryInk,
            selectedInk = colors.brandPrimary,
            selectionWeight = circleSelectionWeightState.value,
        )
    }
    val selectionProgressState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = motion.tabLensSpring(),
        label = "am_circle_tab_selection",
    )
    val dynamicPalette = LocalLiquidGlassPalette.current
    val effectiveTier = if (blurEnabled) glassTier else LiquidGlassTier.FEATHER_STATIC
    val circleEngine = resolveGlassEngine(
        tier = effectiveTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val resolveCircleTint: (Float?) -> Color = { darkness ->
        resolveDockGlassTint(
            colors = colors,
            engine = circleEngine,
            isMiniPlayer = false,
            palette = dynamicPalette,
            backdropDarkness = darkness,
            glassTier = effectiveTier,
        )
    }
    val dockOptics = LocalLiquidGlassTuning.current.optics.dockCapsule
    val destinationLabel = stringResource(destination.labelRes)

    LiquidGlassCircleButton(
        onClick = onClick,
        contentDescription = destinationLabel,
        style = LiquidGlassStyle.CLEAR,
        tintColor = resolveCircleTint(backdropDarkness),
        tintColorProvider = backdropDarknessProvider?.let { { resolveCircleTint(it()) } },
        faceDarkFractionProvider = { readDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
        backdrop = if (blurEnabled) backdrop else null,
        glassTier = effectiveTier,
        blurRadius = dockOptics.blurRadius,
        refractionHeight = dockOptics.refractionHeight,
        refractionAmount = dockOptics.refractionAmount,
        allowVerticalScrollYield = false,
        role = Role.Tab,
        canSampleBackdrop = canSampleBackdrop,
        modifier = modifier
            .automationTargetHook(
                AutomationTargetHookSpec(
                    id = tabAutomationTargetId(destination),
                    role = "tab",
                    label = destinationLabel,
                    selected = selected,
                    onClick = onClick,
                ),
            )
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .testTag(destination.testTag)
            .semantics {
                this.selected = selected
            },
    ) {
        Box(
            modifier = Modifier
                .padding(DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP.dp)
                .matchParentSize()
                .graphicsLayer {
                    val p = selectionProgressState.value.coerceIn(0f, 1.08f)
                    val s = lerp(0.76f, 1f, p)
                    scaleX = s
                    scaleY = s
                    alpha = p.coerceIn(0f, 1f)
                }
                .clip(AmShapes.Pill)
                .drawBehind {
                    val activeCircleFill = resolveTabLensSurfaceTokens(
                        isDark = colors.isDark,
                        liquidIntensity = 0f,
                        backdropDarkness = readDarkness() ?: if (colors.isDark) 1f else 0f,
                    )
                    drawRect(activeCircleFill.fillColor.copy(alpha = activeCircleFill.liveFillAlpha))
                },
        )
        AmTintedIcon(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            tint = animatedTint,
            modifier = Modifier
                .size(iconSize)
                .mochiBounce(trigger = selected, depth = 0.16f)
                .graphicsLayer {
                    val s = lerp(1f, 1.08f, selectionProgressState.value.coerceIn(0f, 1.08f))
                    scaleX = s
                    scaleY = s
                },
        )
    }
}

@Composable
internal fun AmFloatingTabItem(
    destination: AmTabDestination,
    selected: Boolean,
    bounceSelected: Boolean = selected,
    tabIndex: Int,
    tabCount: Int = AmTabDestination.DefaultPrimaryTabs.size,
    isMotionActive: Boolean,
    indicatorProgressProvider: () -> Float,
    onSemanticClick: () -> Unit,
    modifier: Modifier = Modifier,
    unselectedTint: ColorProducer,
    lensProximityProvider: () -> Float = { 0f },
) {
    val colors = AmTheme.colors
    val icon = destinationIcon(destination)
    val destinationLabel = stringResource(destination.labelRes)
    val itemMetrics = remember(tabCount) { resolveDockTabItemMetrics(tabCount) }
    // Animate only selection weight (0f <-> 1f) so unselectedTint follows backdropDarkness
    // frame-for-frame in lockstep with MiniPlayer and Search controls without restarting a tween.
    val selectionWeightState = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "am_floating_tab_selection_weight",
    )
    val animatedTint = ColorProducer {
        val weight = if (isMotionActive) {
            AmTabLensMath.computeTabLabelSelectionWeight(indicatorProgressProvider(), tabIndex)
        } else {
            selectionWeightState.value
        }
        resolveTabItemForegroundColor(
            unselectedInk = unselectedTint(),
            selectedInk = colors.brandPrimary,
            selectionWeight = weight,
        )
    }
    val selectedBrandTint = remember(colors.brandPrimary) { ColorProducer { colors.brandPrimary } }
    val baseLabelStyle = AmTheme.typography.caption1
    val normalLabelStyle = remember(baseLabelStyle, itemMetrics) {
        baseLabelStyle.copy(
            fontSize = itemMetrics.labelFontSizeSp.sp,
            lineHeight = itemMetrics.labelLineHeightSp.sp,
            fontWeight = FontWeight.Normal,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }
    val boldLabelStyle = remember(baseLabelStyle, itemMetrics) {
        baseLabelStyle.copy(
            fontSize = itemMetrics.labelFontSizeSp.sp,
            lineHeight = itemMetrics.labelLineHeightSp.sp,
            fontWeight = FontWeight.SemiBold,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }

    Column(
        modifier = modifier
            .automationTargetHook(
                AutomationTargetHookSpec(
                    id = tabAutomationTargetId(destination),
                    role = "tab",
                    label = destinationLabel,
                    selected = selected,
                    onClick = onSemanticClick,
                ),
            )
            .fillMaxHeight()
            .padding(horizontal = itemMetrics.horizontalPaddingDp.dp, vertical = 2.dp)
            .graphicsLayer {
                val activeBoost = lensProximityProvider().coerceIn(0f, 1.15f)
                val s = 1f + 0.12f * activeBoost
                scaleX = s
                scaleY = s
            }
            .testTag(destination.testTag)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                this.contentDescription = destinationLabel
                this.role = Role.Tab
                onClick(label = destinationLabel) {
                    onSemanticClick()
                    true
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AmTintedIcon(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            tint = animatedTint,
            modifier = Modifier
                .size(itemMetrics.iconSizeDp.dp)
                .mochiBounce(trigger = bounceSelected, depth = 0.16f),
        )
        Spacer(modifier = Modifier.height(DOCK_TAB_ICON_LABEL_GAP_DP.dp))
        if (!isMotionActive) {
            // Single text layer at rest: zero idle overhead
            BasicText(
                text = destinationLabel,
                color = animatedTint,
                style = if (selected) boldLabelStyle else normalLabelStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            // Smooth Normal <-> SemiBold crossfade driven continuously by live indicator position
            Box(contentAlignment = Alignment.Center) {
                BasicText(
                    text = destinationLabel,
                    color = unselectedTint,
                    style = normalLabelStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        alpha = 1f - AmTabLensMath.computeTabLabelSelectionWeight(
                            indicatorProgressProvider(),
                            tabIndex,
                        )
                    },
                )
                BasicText(
                    text = destinationLabel,
                    color = selectedBrandTint,
                    style = boldLabelStyle,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer {
                        alpha = AmTabLensMath.computeTabLabelSelectionWeight(
                            indicatorProgressProvider(),
                            tabIndex,
                        )
                    },
                )
            }
        }
    }
}

@Composable
fun amTabDestinationIcon(
    destination: AmTabDestination,
    selected: Boolean = true,
): ImageVector = when (destination) {
    AmTabDestination.LISTEN_NOW -> AmIcons.ListenNow
    AmTabDestination.LIBRARY -> AmIcons.Library
    AmTabDestination.SEARCH -> AmIcons.Search
    AmTabDestination.PLAYLISTS -> WeiloMochiIcons.listView(selected = selected)
    AmTabDestination.ARTISTS -> WeiloMochiIcons.people(selected = selected)
    AmTabDestination.ALBUMS -> WeiloMochiIcons.albums(selected = selected)
    AmTabDestination.SONGS -> WeiloMochiIcons.musicalNote(selected = selected)
    AmTabDestination.STARRED -> WeiloMochiIcons.star(selected = selected)
    AmTabDestination.GENRES -> WeiloMochiIcons.musicalNotes(selected = selected)
    AmTabDestination.DOWNLOADS -> WeiloMochiIcons.cloudDownload(selected = selected)
    AmTabDestination.MUSIC_FOLDERS -> WeiloMochiIcons.folder(selected = selected)
    AmTabDestination.PODCASTS -> WeiloMochiIcons.radio(selected = selected)
}

@Composable
internal fun destinationIcon(destination: AmTabDestination): ImageVector =
    amTabDestinationIcon(destination = destination, selected = true)

private fun tabAutomationTargetId(destination: AmTabDestination): String = when (destination) {
    AmTabDestination.LISTEN_NOW -> "tab.home"
    AmTabDestination.LIBRARY -> "tab.library"
    AmTabDestination.SEARCH -> "tab.search"
    else -> "tab.${destination.name.lowercase()}"
}
