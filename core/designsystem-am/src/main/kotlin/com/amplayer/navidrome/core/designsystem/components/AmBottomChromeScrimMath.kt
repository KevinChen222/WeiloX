package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.liquidglass.optics.BackdropSampleRegion
import com.amplayer.navidrome.core.liquidglass.optics.BackdropSurfaceVeil

/**
 * Content- and theme-aware vertical gradient stops for the soft bottom-edge shadow/veil rendered
 * beneath [AmSplitGlassBottomDock] (covering both the regular TabBar dock and compact inline dock).
 *
 * Calibrated against the iOS 26 Apple Music bottom gradient curve:
 * - Light theme over bright/white backgrounds (`backdropDarkness = 0f`): clean canvas-white mist
 *   that softly dissolves scrolling text without leaving a muddy gray smudge.
 * - Light theme over dark/colorful imagery (`backdropDarkness = 1f`): smooth translucent black
 *   shadow peaking near `0.30f` alpha so dark thumbnails anchor the floating glass pills cleanly.
 * - Dark theme: matches the same directional tone law — deeper black vignette (`~0.72f` over dark
 *   content, relaxing subtly on pitch-black canvases) softening cleanly to `~0.38f` over bright covers.
 */
@Immutable
internal data class AmBottomDockEdgeScrimTokens(
    val stop0Color: Color,
    val stop1Color: Color,
    val stop2Color: Color,
    val stop3Color: Color,
)

/**
 * Vertical top/bottom bounds (in px) for the bottom gradient shadow so the falloff begins gently
 * above the dock row (`~0.45 * barRowHeight` in dark mode, `~0.12 * barRowHeight` in light mode)
 * with zero horizontal seam.
 */
@Immutable
internal data class AmBottomDockEdgeScrimBounds(
    val topY: Float,
    val bottomY: Float,
)

internal fun computeBottomDockEdgeScrimBounds(
    containerHeightPx: Float,
    barRowHeightPx: Float,
    navBarBottomPx: Float,
    extraBottomBleedPx: Float,
    isDark: Boolean = true,
): AmBottomDockEdgeScrimBounds {
    val safeContainer = if (containerHeightPx.isFinite()) containerHeightPx.coerceAtLeast(1f) else 1f
    val safeRow = if (barRowHeightPx.isFinite()) barRowHeightPx.coerceAtLeast(1f) else 1f
    val safeNav = if (navBarBottomPx.isFinite()) navBarBottomPx.coerceAtLeast(0f) else 0f
    val safeBleed = if (extraBottomBleedPx.isFinite()) extraBottomBleedPx.coerceAtLeast(0f) else 0f
    val topExtentMultiplier = if (isDark) 1.45f else 1.12f
    val topY = safeContainer - safeRow * topExtentMultiplier
    val bottomY = (safeContainer + safeNav + safeBleed).coerceAtLeast(topY + 1f)
    return AmBottomDockEdgeScrimBounds(topY = topY, bottomY = bottomY)
}

internal fun resolveBottomDockEdgeScrimTokens(
    isDark: Boolean,
    canvasColor: Color = if (isDark) Color.Black else Color.White,
    backdropDarkness: Float = if (isDark) 1f else 0f,
    contentBrightness: Float? = null,
): AmBottomDockEdgeScrimTokens {
    val darkness = if (backdropDarkness.isFinite()) {
        backdropDarkness.coerceIn(0f, 1f)
    } else if (isDark) {
        1f
    } else {
        0f
    }
    return if (isDark) {
        // Dark theme matches the same directional law as light theme (reference video):
        // dark content behind the dock gets a deeper dark vignette, while bright/white artwork
        // behind the dock softens cleanly so bright covers are never crushed under a heavier slab.
        val pitchBlackEase = if (contentBrightness != null && contentBrightness.isFinite()) {
            lerp(0.86f, 1.0f, (contentBrightness / 0.10f).coerceIn(0f, 1f))
        } else {
            1f
        }
        val overDark = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.20f * pitchBlackEase),
            stop2Color = Color.Black.copy(alpha = 0.52f * pitchBlackEase),
            stop3Color = Color.Black.copy(alpha = 0.72f * pitchBlackEase),
        )
        val overBright = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.08f),
            stop2Color = Color.Black.copy(alpha = 0.24f),
            stop3Color = Color.Black.copy(alpha = 0.38f),
        )
        if (darkness >= 0.999f) overDark
        else if (darkness <= 0.001f) overBright
        else lerpBottomDockEdgeScrimTokens(overBright, overDark, darkness)
    } else {
        // Light theme: clean canvas-matched pure white mist over bright pages (zero gray/dark
        // seam on pure white backgrounds), smoothly shifting to a restrained soft shadow over
        // dark covers so floating light frosted pills lift cleanly above imagery.
        val overBright = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = canvasColor.copy(alpha = 0.14f),
            stop2Color = canvasColor.copy(alpha = 0.38f),
            stop3Color = canvasColor.copy(alpha = 0.58f),
        )
        val overDark = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.04f),
            stop2Color = Color.Black.copy(alpha = 0.12f),
            stop3Color = Color.Black.copy(alpha = 0.20f),
        )
        if (darkness <= 0.001f) overBright
        else if (darkness >= 0.999f) overDark
        else lerpBottomDockEdgeScrimTokens(overBright, overDark, darkness)
    }
}

private fun lerpBottomDockEdgeScrimTokens(
    start: AmBottomDockEdgeScrimTokens,
    stop: AmBottomDockEdgeScrimTokens,
    fraction: Float,
): AmBottomDockEdgeScrimTokens = AmBottomDockEdgeScrimTokens(
    stop0Color = lerpColor(start.stop0Color, stop.stop0Color, fraction),
    stop1Color = lerpColor(start.stop1Color, stop.stop1Color, fraction),
    stop2Color = lerpColor(start.stop2Color, stop.stop2Color, fraction),
    stop3Color = lerpColor(start.stop3Color, stop.stop3Color, fraction),
)

internal fun computeBottomDockEdgeScrimAlpha(sheetExpandProgress: Float): Float {
    if (!sheetExpandProgress.isFinite()) return 1f
    val p = sheetExpandProgress.coerceIn(0f, 1f)
    return (1f - AmJellyPhysics.smoothstep((p / 0.35f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
}

/**
 * Theme-locked foreground ink tokens shared by the floating Bottom Dock capsules, circular
 * Search/Close buttons, and MiniPlayer chrome.
 *
 * Foreground polarity strictly follows theme polarity (Light -> dark/black ink, Dark -> white ink)
 * and never inverts on backdrop luminance: in Light mode, primary titles and controls remain crisp
 * `#000000` while secondary subtitles gently deepen (`#6C6C6C` on white -> `#3A3533` over dark
 * covers) to maintain strong legibility on tinted light frosted glass.
 */
@Immutable
data class AmDockAdaptiveForegroundTokens(
    val primaryInk: Color,
    val secondaryInk: Color,
    val placeholderInk: Color,
)

internal fun resolveDockAdaptiveForegroundTokens(
    isDarkTheme: Boolean,
    defaultPrimary: Color,
    defaultSecondary: Color,
    backdropDarkness: Float?,
): AmDockAdaptiveForegroundTokens {
    if (isDarkTheme) {
        if (backdropDarkness == null || !backdropDarkness.isFinite()) {
            return AmDockAdaptiveForegroundTokens(
                primaryInk = defaultPrimary,
                secondaryInk = defaultSecondary,
                placeholderInk = defaultSecondary.copy(alpha = 0.72f),
            )
        }
        return AmDockAdaptiveForegroundTokens(
            primaryInk = Color(0xFFF7F7FA),
            secondaryInk = Color(0xFFEBEBF5).copy(alpha = 0.70f),
            placeholderInk = Color(0xFFEBEBF5).copy(alpha = 0.54f),
        )
    }
    val overBrightSecondary = Color(0xFF6C6C6C)
    val overDarkSecondary = Color(0xFF3A3533)
    val overBrightPlaceholder = Color(0xFF7A7A84)
    val overDarkPlaceholder = Color(0xFF4A4A52)
    if (backdropDarkness == null || !backdropDarkness.isFinite()) {
        return AmDockAdaptiveForegroundTokens(
            primaryInk = defaultPrimary,
            secondaryInk = overBrightSecondary,
            placeholderInk = overBrightPlaceholder,
        )
    }
    val darkness = backdropDarkness.coerceIn(0f, 1f)
    return AmDockAdaptiveForegroundTokens(
        primaryInk = Color(0xFF000000),
        secondaryInk = lerpColor(overBrightSecondary, overDarkSecondary, darkness),
        placeholderInk = lerpColor(overBrightPlaceholder, overDarkPlaceholder, darkness),
    )
}

/**
 * Resolves a tab item's foreground tint by blending the already-animated adaptive [unselectedInk]
 * toward [selectedInk] using only the independent [selectionWeight] (`0f..1f`).
 *
 * Keeping selection animation decoupled from [unselectedInk] guarantees that unselected tabs track
 * `backdropDarkness` transitions frame-for-frame in lockstep with MiniPlayer and Search controls
 * without restarting a `tween` on every frame of the 760ms luminance sweep.
 */
internal fun resolveTabItemForegroundColor(
    unselectedInk: Color,
    selectedInk: Color,
    selectionWeight: Float,
): Color {
    val w = if (selectionWeight.isFinite()) selectionWeight.coerceIn(0f, 1f) else 0f
    return when {
        w <= 0.001f -> unselectedInk
        w >= 0.999f -> selectedInk
        else -> lerpColor(unselectedInk, selectedInk, w)
    }
}

/**
 * Resolves normalized `[0f, 1f]` behind-dock luminance sampling regions aligned to where adaptive
 * black/white bottom-bar text and icons render across every dock state, excluding outer glass rims,
 * inter-capsule gaps, and opaque MiniPlayer cover artwork.
 */
internal fun resolveDockTextProbeRegions(
    selectedTab: AmTabDestination,
    isCompactInline: Boolean = false,
    isSearchMode: Boolean = false,
    isSearchActive: Boolean = false,
    isSearchImeOpen: Boolean = false,
    primaryTabs: List<AmTabDestination> = AmTabDestination.DefaultPrimaryTabs,
): List<BackdropSampleRegion> = when {
    isSearchMode && isSearchImeOpen -> listOf(
        // State C: [Search input][✕] — focus on search text field + close button
        BackdropSampleRegion(left = 0.06f, top = 0.24f, right = 0.78f, bottom = 0.76f, weight = 3.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.28f, right = 0.96f, bottom = 0.72f, weight = 0.8f),
    )

    isSearchMode && isSearchActive -> listOf(
        // State D: [Return tab circle][Search input][✕]
        BackdropSampleRegion(left = 0.04f, top = 0.28f, right = 0.14f, bottom = 0.72f, weight = 0.8f),
        BackdropSampleRegion(left = 0.20f, top = 0.24f, right = 0.80f, bottom = 0.76f, weight = 3.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.28f, right = 0.96f, bottom = 0.72f, weight = 0.8f),
    )

    isSearchMode -> listOf(
        // State B: [Return tab circle][Search placeholder pill]
        BackdropSampleRegion(left = 0.04f, top = 0.28f, right = 0.14f, bottom = 0.72f, weight = 0.8f),
        BackdropSampleRegion(left = 0.20f, top = 0.24f, right = 0.90f, bottom = 0.76f, weight = 3.5f),
    )

    isCompactInline -> listOf(
        // Compact inline 44dp row: [Left tab circle (red)] [gap] [Art | Title+Artist | Play] [gap] [Search]
        // Weight the left-aligned title/artist text strip highest, exclude opaque artwork [0.16..0.30] and gaps.
        BackdropSampleRegion(left = 0.30f, top = 0.18f, right = 0.58f, bottom = 0.82f, weight = 4.0f),
        BackdropSampleRegion(left = 0.58f, top = 0.20f, right = 0.81f, bottom = 0.80f, weight = 1.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.26f, right = 0.96f, bottom = 0.74f, weight = 0.8f),
    )

    else -> {
        val effectiveTabs = if (primaryTabs.size >= 2) primaryTabs else AmTabDestination.DefaultPrimaryTabs
        if (effectiveTabs.size == 2) {
            // Expanded 54dp 2-tab bar: [主页 | 资料库] [7dp gap] [🔍]
            // Selected tab uses fixed brandPrimary red; prioritize the unselected adaptive-ink tab's
            // icon+label band (extra emphasis on label text v ∈ [0.56..0.84]) + Search icon.
            val isSecondSelected = selectedTab == effectiveTabs[1]
            val adaptiveTabLeft = if (isSecondSelected) 0.10f else 0.48f
            val adaptiveTabRight = if (isSecondSelected) 0.34f else 0.74f
            val selectedTabLeft = if (isSecondSelected) 0.48f else 0.10f
            val selectedTabRight = if (isSecondSelected) 0.74f else 0.34f
            listOf(
                BackdropSampleRegion(
                    left = adaptiveTabLeft,
                    top = 0.18f,
                    right = adaptiveTabRight,
                    bottom = 0.84f,
                    weight = 2.5f,
                ),
                BackdropSampleRegion(
                    left = adaptiveTabLeft,
                    top = 0.56f,
                    right = adaptiveTabRight,
                    bottom = 0.84f,
                    weight = 1.5f,
                ),
                BackdropSampleRegion(
                    left = 0.87f,
                    top = 0.28f,
                    right = 0.96f,
                    bottom = 0.72f,
                    weight = 1.2f,
                ),
                BackdropSampleRegion(
                    left = selectedTabLeft,
                    top = 0.18f,
                    right = selectedTabRight,
                    bottom = 0.84f,
                    weight = 0.35f,
                ),
            )
        } else {
            // Expanded 3..4 tab bar: partition the left capsule span [0.04..0.78] across N slots,
            // prioritizing unselected adaptive-ink icon+label bands and keeping Search circle weight.
            val capsuleLeft = 0.04f
            val capsuleSpan = 0.74f
            val slotSpan = capsuleSpan / effectiveTabs.size.toFloat()
            val slotInset = slotSpan * 0.12f
            val selectedIdx = effectiveTabs.indexOf(selectedTab)
            val unselectedCount = (effectiveTabs.size - if (selectedIdx >= 0) 1 else 0).coerceAtLeast(1)
            val unselectedFullWeight = 2.5f / unselectedCount.toFloat()
            val unselectedLabelWeight = 1.5f / unselectedCount.toFloat()
            buildList {
                effectiveTabs.forEachIndexed { idx, _ ->
                    val left = capsuleLeft + idx * slotSpan + slotInset
                    val right = capsuleLeft + (idx + 1) * slotSpan - slotInset
                    if (idx == selectedIdx) {
                        add(
                            BackdropSampleRegion(
                                left = left,
                                top = 0.18f,
                                right = right,
                                bottom = 0.84f,
                                weight = 0.35f,
                            ),
                        )
                    } else {
                        add(
                            BackdropSampleRegion(
                                left = left,
                                top = 0.18f,
                                right = right,
                                bottom = 0.84f,
                                weight = unselectedFullWeight,
                            ),
                        )
                        add(
                            BackdropSampleRegion(
                                left = left,
                                top = 0.56f,
                                right = right,
                                bottom = 0.84f,
                                weight = unselectedLabelWeight,
                            ),
                        )
                    }
                }
                add(
                    BackdropSampleRegion(
                        left = 0.87f,
                        top = 0.28f,
                        right = 0.96f,
                        bottom = 0.72f,
                        weight = 1.2f,
                    ),
                )
            }
        }
    }
}

private fun effectiveFeatheredGlassVeilAlpha(rawAlpha: Float): Float {
    val a = rawAlpha.coerceIn(0f, 1f)
    return (a - 0.2304f * a * a).coerceIn(0f, 1f)
}

/**
 * Resolves the effective optical glass veil composited behind bottom-bar text and icons for WCAG
 * legibility evaluation in [analyzeBackdropPixels].
 *
 * Derived from [resolveDockGlassTint] and `drawInsetFeatheredGlassVeil`'s interior effective alpha
 * (`a - 0.2304 * a^2`), calibrated for Light mode's `vibrancy()` lift over dark saturated covers
 * and Dark mode's darker glass veil over medium-light covers.
 */
internal fun resolveDockProbeSurfaceVeil(isDarkSurface: Boolean): BackdropSurfaceVeil =
    if (isDarkSurface) {
        BackdropSurfaceVeil(
            overBright = Color(0xFF121216).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.48f) * 0.56f,
            ),
            overDark = Color(0xFF1A1A1E).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.36f) * 0.49f,
            ),
        )
    } else {
        BackdropSurfaceVeil(
            overBright = Color(0xFFF3F3F7).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.44f) * 0.125f,
            ),
            overDark = Color(0xFFEAEAF0).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.38f) * 0.086f,
            ),
        )
    }
