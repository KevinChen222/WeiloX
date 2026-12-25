package com.amplayer.navidrome.core.designsystem.components

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledFadeSpec
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceLightWeight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawLiquidInteractiveHighlight
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import ui.feice.mochi.effect.content.mochiBounce

/**
 * Single persistent Liquid Glass Search capsule that smoothly morphs between:
 * - State A (`expandFraction = 0f`): standalone circular Search tab button (`🔍`) with liquid
 *   press bloom & tactile swell.
 * - State B (`expandFraction = 1f, !isSearchActive`): wide Search Bar pill displaying leading `🔍`
 *   and placeholder text; tapping anywhere activates search input and opens the soft keyboard.
 * - State C / D (`expandFraction = 1f, isSearchActive`): live editable `BasicTextField` with
 *   brand-accent cursor, inline clear-text button when non-empty, and `ImeAction.Search` commit.
 */
@Composable
internal fun AmLiquidGlassSearchCapsule(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCommitSearch: (String) -> Unit,
    isSearchMode: Boolean,
    isSearchActive: Boolean,
    expandFraction: Float,
    contentAlpha: Float,
    barHeightDp: Dp,
    collapsedIconSize: Dp,
    focusRequester: FocusRequester,
    focusRequestToken: Int,
    onEnterSearchTab: () -> Unit,
    onActivateSearchInput: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    backdropDarkness: Float? = null,
    placeholderText: String = stringResource(R.string.am_search_placeholder),
    canSampleBackdrop: (() -> Boolean)? = null,
    modifier: Modifier = Modifier,
    backdropDarknessProvider: (() -> Float)? = null,
    useFastRoundRectProvider: (() -> Boolean)? = null,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val reducedMotion = rememberReducedMotion()
    val keyboardController = LocalSoftwareKeyboardController.current
    val glassTuning = LocalLiquidGlassTuning.current
    val highlightTuning = glassTuning.pressHighlight
    val dockOptics = glassTuning.optics.dockCapsule
    val dynamicPalette = LocalLiquidGlassPalette.current
    val buttonState = rememberLiquidButtonState()

    val effectiveTier = if (blurEnabled) glassTier else LiquidGlassTier.FEATHER_STATIC
    val resolvedEngine = resolveGlassEngine(
        tier = effectiveTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val currentSearchDarknessProvider by rememberUpdatedState(backdropDarknessProvider)
    val readSearchDarkness: () -> Float? = remember(backdropDarkness) {
        { currentSearchDarknessProvider?.invoke() ?: backdropDarkness }
    }
    val capsuleTint = resolveDockGlassTint(
        colors = colors,
        engine = resolvedEngine,
        isMiniPlayer = false,
        palette = dynamicPalette,
        backdropDarkness = backdropDarkness,
        glassTier = effectiveTier,
    )

    var lastHandledFocusToken by remember { mutableIntStateOf(focusRequestToken) }
    LaunchedEffect(isSearchMode, isSearchActive, focusRequestToken) {
        if (isSearchMode && isSearchActive && focusRequestToken > 0 && focusRequestToken != lastHandledFocusToken) {
            lastHandledFocusToken = focusRequestToken
            // Ensure BasicTextField node is attached before requesting focus & showing IME.
            withFrameNanos { }
            val focused = runSuspendCatching { focusRequester.requestFocus() }.isSuccess
            if (!focused) {
                withFrameNanos { }
                runSuspendCatching { focusRequester.requestFocus() }
            }
            keyboardController?.show()
        } else if (!isSearchActive) {
            lastHandledFocusToken = focusRequestToken
        }
    }

    val safeExpand = expandFraction.coerceIn(0f, 1f)
    val safeContentAlpha = contentAlpha.coerceIn(0f, 1f)
    val iconSizeDp = lerp(collapsedIconSize.value, 18f, safeExpand).dp
    val collapsedIconStartDp = ((barHeightDp.value - collapsedIconSize.value) * 0.5f).coerceAtLeast(8f)
    val iconStartDp = lerp(collapsedIconStartDp, 16f, safeExpand).dp
    val readForeground = rememberDockAdaptiveForeground(readSearchDarkness)
    val iconTint = ColorProducer {
        val inks = readForeground()
        lerpColor(inks.primaryInk, inks.secondaryInk, safeExpand)
    }
    val searchTabLabel = stringResource(AmTabDestination.SEARCH.labelRes)
    val clearSearchDescription = stringResource(R.string.am_search_clear_query)

    val useLiquidTapGesture = !isSearchMode || !isSearchActive
    val gestureModifier = if (useLiquidTapGesture) {
        Modifier.liquidButtonGesture(
            state = buttonState,
            enabled = true,
            allowVerticalScrollYield = false,
            role = if (isSearchMode) Role.Button else Role.Tab,
            contentDescription = searchTabLabel,
            onClick = {
                haptics.tick()
                if (!isSearchMode) {
                    onEnterSearchTab()
                } else {
                    onActivateSearchInput()
                }
            },
        )
    } else {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {
            onActivateSearchInput()
        }
    }

    Box(
        modifier = modifier
            .automationTargetHook(
                AutomationTargetHookSpec(
                    id = if (isSearchMode) "search.input" else "tab.search",
                    role = if (isSearchMode) "text_field" else "tab",
                    label = searchTabLabel,
                    selected = if (isSearchMode) null else false,
                    value = if (isSearchMode) searchQuery else null,
                    onClick = if (!isSearchMode) onEnterSearchTab else onActivateSearchInput,
                    onInputText = if (isSearchMode) onSearchQueryChange else null,
                ),
            )
            .previewChromeCapsuleOccluder(zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE, alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f })
            .testTag(if (isSearchMode) "bottom_docked_search_pill" else AmTabDestination.SEARCH.testTag)
            .semantics { if (!isSearchMode) { this.selected = false; this.contentDescription = searchTabLabel; this.role = Role.Tab } }
            .then(gestureModifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Persistent Liquid Glass capsule surface with directional touch swell & highlight
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val def = buttonState.currentDeformation(size, density, reducedMotion)
                    val damp = if (isSearchMode) 0.45f else 1f
                    translationX = def.translationX * damp
                    translationY = def.translationY * damp
                    scaleX = lerp(1f, def.scaleX, damp)
                    scaleY = lerp(1f, def.scaleY, damp)
                    transformOrigin = TransformOrigin(def.pivotX, def.pivotY)
                }
                .liquidGlassSurface(
                    shape = AmShapes.Pill,
                    blurRadius = dockOptics.blurRadius,
                    tintColor = capsuleTint,
                    borderColor = colors.glassBorderHighlight,
                    blurEnabled = blurEnabled,
                    showBorder = true,
                    glassTier = effectiveTier,
                    backdrop = if (blurEnabled) backdrop else null,
                    refractionHeight = dockOptics.refractionHeight,
                    refractionAmount = dockOptics.refractionAmount,
                    canSampleBackdrop = canSampleBackdrop,
                    elevationShadow = {
                        resolveLiquidGlassElevationShadow(
                            isDarkSurface = colors.isDark,
                            backdropDarkness = readSearchDarkness(),
                        )
                    },
                    outerContactStrokeColor = resolveLiquidGlassOuterContactStrokeColor(
                        isDarkSurface = colors.isDark,
                        backdropDarkness = backdropDarkness,
                    ),
                    tintColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveDockGlassTint(
                                colors = colors,
                                engine = resolvedEngine,
                                isMiniPlayer = false,
                                palette = dynamicPalette,
                                backdropDarkness = readSearchDarkness(),
                                glassTier = effectiveTier,
                            )
                        }
                    } else {
                        null
                    },
                    outerContactStrokeColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveLiquidGlassOuterContactStrokeColor(
                                isDarkSurface = colors.isDark,
                                backdropDarkness = readSearchDarkness(),
                            )
                        }
                    } else {
                        null
                    },
                    useFastRoundRect = useFastRoundRectProvider,
                    faceDarkFraction = backdropDarkness?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f,
                    faceDarkFractionProvider = { readSearchDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
                )
                .clip(AmShapes.Pill)
                .drawWithContent {
                    drawContent()
                    if (buttonState.pressProgress > 0.002f) {
                        val def = buttonState.currentDeformation(size, density, reducedMotion)
                        val liveLightWeight = resolveLiquidGlassSurfaceLightWeight(
                            isDarkSurface = colors.isDark,
                            faceDarkFraction = readSearchDarkness(),
                        )
                        drawLiquidInteractiveHighlight(
                            deformation = def,
                            shape = AmShapes.Pill,
                            highlightColor = Color.White,
                            isLightSurface = liveLightWeight >= 0.5f,
                            tuning = highlightTuning,
                            lightSurfaceWeight = liveLightWeight,
                        )
                    }
                },
        )

        // Leading search icon smoothly glides from centered circle icon -> search bar leading slot
        AmTintedIcon(
            painter = rememberVectorPainter(AmIcons.Search),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier
                .padding(start = iconStartDp)
                .size(iconSizeDp)
                .mochiBounce(trigger = isSearchMode, depth = 0.16f)
                .graphicsLayer {
                    val def = buttonState.currentDeformation(size, density, reducedMotion)
                    val s = (1f + (def.scaleX + def.scaleY - 2f) * 0.14f).coerceIn(0.98f, 1.06f)
                    scaleX = s
                    scaleY = s
                },
        )

        // Search input / placeholder text revealed inside the expanding capsule
        if (safeContentAlpha > 0.01f) {
            val placeholderVisible = searchQuery.isEmpty()
            val placeholderAlphaSpec = rememberScaledFadeSpec(fadeOut = !placeholderVisible)
            val placeholderAlphaState = animateFloatAsState(
                targetValue = if (placeholderVisible) 1f else 0f,
                animationSpec = placeholderAlphaSpec,
                label = "dock_search_placeholder_alpha",
            )
            val showPlaceholder by remember {
                derivedStateOf { placeholderVisible || placeholderAlphaState.value > 0.001f }
            }
            val placeholderSettled by remember {
                derivedStateOf { placeholderVisible && placeholderAlphaState.value >= 0.999f }
            }

            val clearVisible = isSearchMode && isSearchActive && searchQuery.isNotEmpty()
            val clearScaleSpec = rememberScaledMochiSpring(
                if (clearVisible) AmMotion.Pop else AmMotion.Control,
            )
            val clearAlphaSpec = rememberScaledFadeSpec(fadeOut = !clearVisible)
            val clearScaleState = animateFloatAsState(
                targetValue = if (clearVisible) 1f else 0f,
                animationSpec = clearScaleSpec,
                label = "dock_search_clear_scale",
            )
            val clearAlphaState = animateFloatAsState(
                targetValue = if (clearVisible) 1f else 0f,
                animationSpec = clearAlphaSpec,
                label = "dock_search_clear_alpha",
            )
            val showClear by remember {
                derivedStateOf {
                    clearVisible || clearScaleState.value > 0.001f || clearAlphaState.value > 0.001f
                }
            }
            val closeIcon = WeiloMochiIcons.close()

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = safeContentAlpha }
                    .padding(start = iconStartDp + iconSizeDp + 10.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (showPlaceholder) {
                        BasicText(
                            text = placeholderText,
                            color = ColorProducer { readForeground().placeholderInk },
                            style = AmTheme.typography.body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (placeholderSettled) {
                                Modifier
                            } else {
                                Modifier.graphicsLayer {
                                    alpha = placeholderAlphaState.value.coerceIn(0f, 1f)
                                }
                            },
                        )
                    }
                    if (isSearchMode && isSearchActive) {
                        AmDockSearchInput(
                            value = searchQuery, onValueChange = onSearchQueryChange,
                            ink = ColorProducer { readForeground().primaryInk }, accentColor = colors.brandPrimary,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onCommitSearch(searchQuery); keyboardController?.hide() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).onFocusChanged { onFocusChanged(it.isFocused) }.testTag("m1_search_input"),
                        )
                    } else if (searchQuery.isNotEmpty()) {
                        BasicText(
                            text = searchQuery,
                            color = ColorProducer { readForeground().primaryInk },
                            style = AmTheme.typography.body,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Inline quick clear-text icon inside the pill when typing so user can clear text
                // without leaving Active Search, aligned with MochiSearchBar Pop/Control + Fade/FadeOut.
                if (showClear) {
                    val clearBadgeColor = if (colors.isDark) {
                        Color.White.copy(alpha = 0.22f)
                    } else {
                        Color.Black.copy(alpha = 0.14f)
                    }
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .then(
                                if (clearVisible) {
                                    Modifier
                                        .testTag("m1_search_clear")
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = clearSearchDescription
                                        }
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                        ) {
                                            haptics.tick()
                                            onSearchQueryChange("")
                                        }
                                } else {
                                    Modifier
                                },
                            )
                            .graphicsLayer {
                                val s = (0.5f + 0.5f * clearScaleState.value).coerceAtLeast(0f)
                                scaleX = s
                                scaleY = s
                                alpha = clearAlphaState.value.coerceIn(0f, 1f)
                            }
                            .clip(CircleShape)
                            .background(clearBadgeColor, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AmTintedIcon(
                            painter = rememberVectorPainter(closeIcon),
                            contentDescription = null,
                            tint = ColorProducer { readForeground().primaryInk },
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
            }
        }
    }
}

// String BasicTextField takes a TextStyle, so confine color updates to this editable leaf.
@Composable
private fun AmDockSearchInput(
    value: String,
    onValueChange: (String) -> Unit,
    ink: ColorProducer,
    accentColor: Color,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    val cursorBrush = remember(accentColor) { SolidColor(accentColor) }
    val selectionColors = remember(accentColor) {
        TextSelectionColors(
            handleColor = accentColor,
            backgroundColor = accentColor.copy(alpha = 0.30f),
        )
    }
    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = AmTheme.typography.body.copy(color = if (value.isEmpty()) Color.Unspecified else ink()),
            cursorBrush = cursorBrush,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            modifier = modifier,
        )
    }
}

/**
 * Right circular Liquid Glass `✕` cancel button shown beside the expanded Search Bar during
 * Active Search (both with keyboard open and keyboard dismissed).
 */
@Composable
internal fun AmCircularGlassCloseButton(
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdropDarkness: Float? = null,
    iconSize: Dp = 19.dp,
    canSampleBackdrop: (() -> Boolean)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
) {
    val colors = AmTheme.colors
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
    val readCloseDarkness = { backdropDarknessProvider?.invoke() ?: backdropDarkness }
    val readForeground = rememberDockAdaptiveForeground(readCloseDarkness)

    LiquidGlassCircleButton(
        onClick = onClick,
        contentDescription = stringResource(R.string.am_search_exit),
        style = LiquidGlassStyle.CLEAR,
        tintColor = resolveCircleTint(backdropDarkness),
        tintColorProvider = backdropDarknessProvider?.let { { resolveCircleTint(it()) } },
        faceDarkFractionProvider = { readCloseDarkness()?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f },
        backdrop = if (blurEnabled) backdrop else null,
        glassTier = effectiveTier,
        blurRadius = dockOptics.blurRadius,
        refractionHeight = dockOptics.refractionHeight,
        refractionAmount = dockOptics.refractionAmount,
        allowVerticalScrollYield = false,
        role = Role.Button,
        canSampleBackdrop = canSampleBackdrop,
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .testTag("dock_search_close"),
    ) {
        AmTintedIcon(
            painter = rememberVectorPainter(WeiloMochiIcons.close()),
            contentDescription = null,
            tint = ColorProducer { readForeground().primaryInk },
            modifier = Modifier.size(iconSize),
        )
    }
}
