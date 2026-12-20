package com.amplayer.navidrome.core.designsystem.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.R
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Propagates the exact bottom safe-clearance height occupied by the floating TabBar + optional
 * floating MiniPlayer + system navigation bar insets so inner scrolling lists pad their last item
 * cleanly above the frosted glass bottom chrome (`APPLE_MUSIC_UI_SPEC.md` §1.4).
 */
val LocalAmBottomChromePadding: ProvidableCompositionLocal<Dp> = compositionLocalOf { 0.dp }

/**
 * Top-level Apple Music navigation tabs (iOS 26 split layout: left pill hosts the fixed primary
 * tabs [LISTEN_NOW] & [LIBRARY] plus up to 2 user-pinned extra Library tabs — 2..4 total tabs —
 * while the right standalone glass circle hosts [SEARCH]).
 */
@Immutable
enum class AmTabDestination(
    val label: String,
    @param:StringRes val labelRes: Int,
    val testTag: String,
    val wireKey: String,
    val isPinnableExtra: Boolean = false,
) {
    LISTEN_NOW(
        label = "Home",
        labelRes = R.string.am_tab_listen_now,
        testTag = "tab_listen_now",
        wireKey = "home",
    ),
    LIBRARY(
        label = "Library",
        labelRes = R.string.am_tab_library,
        testTag = "tab_library",
        wireKey = "library",
    ),
    SEARCH(
        label = "Search",
        labelRes = R.string.am_tab_search,
        testTag = "tab_search",
        wireKey = "search",
    ),
    PLAYLISTS(
        label = "Playlists",
        labelRes = R.string.am_tab_playlists,
        testTag = "tab_playlists",
        wireKey = "playlists",
        isPinnableExtra = true,
    ),
    ARTISTS(
        label = "Artists",
        labelRes = R.string.am_tab_artists,
        testTag = "tab_artists",
        wireKey = "artists",
        isPinnableExtra = true,
    ),
    ALBUMS(
        label = "Albums",
        labelRes = R.string.am_tab_albums,
        testTag = "tab_albums",
        wireKey = "albums",
        isPinnableExtra = true,
    ),
    SONGS(
        label = "Songs",
        labelRes = R.string.am_tab_songs,
        testTag = "tab_songs",
        wireKey = "songs",
        isPinnableExtra = true,
    ),
    STARRED(
        label = "Favorites",
        labelRes = R.string.am_tab_starred,
        testTag = "tab_starred",
        wireKey = "starred",
        isPinnableExtra = true,
    ),
    GENRES(
        label = "Genres",
        labelRes = R.string.am_tab_genres,
        testTag = "tab_genres",
        wireKey = "genres",
        isPinnableExtra = true,
    ),
    DOWNLOADS(
        label = "Downloads",
        labelRes = R.string.am_tab_downloads,
        testTag = "tab_downloads",
        wireKey = "downloads",
        isPinnableExtra = true,
    ),
    MUSIC_FOLDERS(
        label = "Folders",
        labelRes = R.string.am_tab_music_folders,
        testTag = "tab_music_folders",
        wireKey = "music_folders",
        isPinnableExtra = true,
    ),
    PODCASTS(
        label = "Podcasts",
        labelRes = R.string.am_tab_podcasts,
        testTag = "tab_podcasts",
        wireKey = "podcasts",
        isPinnableExtra = true,
    ),
    ;

    val isPrimaryFixed: Boolean
        get() = this == LISTEN_NOW || this == LIBRARY

    val isPrimaryTab: Boolean
        get() = this != SEARCH

    companion object {
        const val MAX_EXTRA_PINNED_TABS: Int = 2

        val DefaultPrimaryTabs: ImmutableList<AmTabDestination> = persistentListOf(
            LISTEN_NOW,
            LIBRARY,
        )

        val PinnableExtraTabs: ImmutableList<AmTabDestination> = persistentListOf(
            PLAYLISTS,
            ARTISTS,
            ALBUMS,
            SONGS,
            STARRED,
            GENRES,
            DOWNLOADS,
            MUSIC_FOLDERS,
            PODCASTS,
        )

        fun fromWireKeyOrNull(raw: String?): AmTabDestination? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }

        /**
         * Filters to valid pinnable extra tabs, removes duplicates preserving order, and clamps
         * strictly to [MAX_EXTRA_PINNED_TABS] (`0..2`).
         */
        fun sanitizeExtraPinnedTabs(tabs: Collection<AmTabDestination>): ImmutableList<AmTabDestination> {
            if (tabs.isEmpty()) return persistentListOf()
            val seen = LinkedHashSet<AmTabDestination>(MAX_EXTRA_PINNED_TABS)
            for (tab in tabs) {
                if (!tab.isPinnableExtra) continue
                seen.add(tab)
                if (seen.size >= MAX_EXTRA_PINNED_TABS) break
            }
            return seen.toList().toImmutableList()
        }

        fun parseExtraPinnedTabsFromRaw(rawKeys: Collection<String>): ImmutableList<AmTabDestination> {
            if (rawKeys.isEmpty()) return persistentListOf()
            val parsed = rawKeys.mapNotNull(::fromWireKeyOrNull)
            return sanitizeExtraPinnedTabs(parsed)
        }

        /**
         * Builds the ordered left-capsule tab list (`2..4` tabs) with [LISTEN_NOW] always pinned
         * at index `0` (leftmost), up to 2 sanitized extra pinned tabs placed in between, and
         * [LIBRARY] always pinned at `lastIndex` (rightmost):
         * - 0 extras -> `[LISTEN_NOW, LIBRARY]`
         * - 1 extra  -> `[LISTEN_NOW, extra1, LIBRARY]`
         * - 2 extras -> `[LISTEN_NOW, extra1, extra2, LIBRARY]`
         */
        fun resolvePrimaryTabs(extraTabs: Collection<AmTabDestination>): ImmutableList<AmTabDestination> {
            val sanitized = sanitizeExtraPinnedTabs(extraTabs)
            if (sanitized.isEmpty()) return DefaultPrimaryTabs
            return buildList(sanitized.size + 2) {
                add(LISTEN_NOW)
                addAll(sanitized)
                add(LIBRARY)
            }.toImmutableList()
        }
    }
}

/**
 * Mochi-calibrated multi-tab ergonomics metrics for [AmFloatingTabItem] inside the left primary
 * capsule (`2..4` tabs): preserves exact 2-tab defaults while tightening horizontal cell padding
 * and subtly balancing icon optical weight at 3–4 tabs so labels stay crisp and uncrowded on
 * compact 360dp widths.
 */
@Immutable
internal data class AmDockTabItemMetrics(
    val horizontalPaddingDp: Float,
    val iconSizeDp: Float,
    val labelFontSizeSp: Float,
    val labelLineHeightSp: Float,
    val lensPressScaleX: Float,
)

internal fun resolveDockTabItemMetrics(tabCount: Int): AmDockTabItemMetrics = when {
    tabCount <= 2 -> AmDockTabItemMetrics(
        horizontalPaddingDp = 8f,
        iconSizeDp = DOCK_TAB_ICON_SIZE_DP,
        labelFontSizeSp = DOCK_TAB_LABEL_FONT_SIZE_SP,
        labelLineHeightSp = DOCK_TAB_LABEL_LINE_HEIGHT_SP,
        lensPressScaleX = 1.14f,
    )
    tabCount == 3 -> AmDockTabItemMetrics(
        horizontalPaddingDp = 5f,
        iconSizeDp = 21.5f,
        labelFontSizeSp = DOCK_TAB_LABEL_FONT_SIZE_SP,
        labelLineHeightSp = DOCK_TAB_LABEL_LINE_HEIGHT_SP,
        lensPressScaleX = 1.12f,
    )
    else -> AmDockTabItemMetrics(
        horizontalPaddingDp = 3f,
        iconSizeDp = 20.5f,
        labelFontSizeSp = DOCK_TAB_LABEL_FONT_SIZE_SP,
        labelLineHeightSp = DOCK_TAB_LABEL_LINE_HEIGHT_SP,
        lensPressScaleX = 1.10f,
    )
}

/**
 * Immutable render state snapshot for floating MiniPlayer chrome.
 */
@Immutable
internal data class AmMiniPlayerState(
    val title: String,
    val artist: String,
    val coverRequest: SubsonicCoverRequest? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasNext: Boolean = true,
)

/**
 * Calibrated active tab lens & resting mask fill tokens adapting to both theme polarity and the
 * live luminance/color-depth of the real content behind the dock:
 * - Over bright/white backgrounds (`backdropDarkness -> 0f`), renders a crisp dark-neutral
 *   translucent mask pill so the active indicator maintains clean contrast without glare.
 * - Over dark/colorful imagery (`backdropDarkness -> 1f`), lifts smoothly to a luminous translucent
 *   mask pill so the indicator never disappears into dark artwork showing through the glass.
 */
@Immutable
internal data class AmTabLensSurfaceTokens(
    val fillColor: Color,
    val liveFillAlpha: Float,
    val fallbackTopAlpha: Float,
    val fallbackBottomAlpha: Float,
    val brandTintAlpha: Float,
    val restingBorderColor: Color = Color.Transparent,
)

internal fun resolveTabLensSurfaceTokens(
    isDark: Boolean,
    liquidIntensity: Float,
    backdropDarkness: Float = if (isDark) 1f else 0f,
): AmTabLensSurfaceTokens {
    val liquid = if (liquidIntensity.isFinite()) liquidIntensity.coerceIn(0f, 1f) else 0f
    val darkness = LiquidGlassFaceRecipe.clampDarkThemeDarkFraction(
        isDarkTheme = isDark,
        darkFraction = if (backdropDarkness.isFinite()) backdropDarkness else if (isDark) 1f else 0f,
    )
    return if (isDark) {
        // Dark theme over dark content (darkness = 1f) vs bright/white artwork (darkness = 0f).
        // Resting mask is pure neutral translucent lift; active lens clears to crystal glass.
        val overDark = AmTabLensSurfaceTokens(
            fillColor = Color(0xFFE5E5EA),
            liveFillAlpha = lerp(0.16f, 0.04f, liquid),
            fallbackTopAlpha = lerp(0.17f, 0.22f, liquid),
            fallbackBottomAlpha = lerp(0.10f, 0.14f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.04f),
        )
        val overBright = AmTabLensSurfaceTokens(
            fillColor = Color(0xFF0E0E12),
            liveFillAlpha = lerp(0.24f, 0.08f, liquid),
            fallbackTopAlpha = lerp(0.26f, 0.18f, liquid),
            fallbackBottomAlpha = lerp(0.20f, 0.12f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.10f),
        )
        if (darkness >= 0.999f) overDark
        else if (darkness <= 0.001f) overBright
        else lerpTabLensSurfaceTokens(overBright, overDark, darkness)
    } else {
        // Light theme always stays on a crisp dark-neutral resting pill (never inverting to an
        // opaque white slab), subtly adapting depth and bright catchlight over dark covers while
        // keeping pure-white pages completely free of dark border hairlines.
        val overBright = AmTabLensSurfaceTokens(
            fillColor = Color(0xFF1C1C22),
            liveFillAlpha = lerp(0.115f, 0.045f, liquid),
            fallbackTopAlpha = lerp(0.105f, 0.135f, liquid),
            fallbackBottomAlpha = lerp(0.135f, 0.165f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.Transparent,
        )
        val overDark = AmTabLensSurfaceTokens(
            fillColor = Color(0xFF1C1C22),
            liveFillAlpha = lerp(0.135f, 0.045f, liquid),
            fallbackTopAlpha = lerp(0.125f, 0.155f, liquid),
            fallbackBottomAlpha = lerp(0.155f, 0.185f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.16f),
        )
        if (darkness <= 0.001f) overBright
        else if (darkness >= 0.999f) overDark
        else lerpTabLensSurfaceTokens(overBright, overDark, darkness)
    }
}

private fun lerpTabLensSurfaceTokens(
    start: AmTabLensSurfaceTokens,
    stop: AmTabLensSurfaceTokens,
    fraction: Float,
): AmTabLensSurfaceTokens = AmTabLensSurfaceTokens(
    fillColor = lerpColor(start.fillColor, stop.fillColor, fraction),
    liveFillAlpha = lerp(start.liveFillAlpha, stop.liveFillAlpha, fraction),
    fallbackTopAlpha = lerp(start.fallbackTopAlpha, stop.fallbackTopAlpha, fraction),
    fallbackBottomAlpha = lerp(start.fallbackBottomAlpha, stop.fallbackBottomAlpha, fraction),
    brandTintAlpha = lerp(start.brandTintAlpha, stop.brandTintAlpha, fraction),
    restingBorderColor = lerpColor(start.restingBorderColor, stop.restingBorderColor, fraction),
)

/**
 * Frame-accurate melt state for MiniPlayer text, controls, and artwork as the Now Playing sheet
 * begins expanding from the bottom dock.
 */
@Immutable
data class AmMiniPlayerExpandMelt(
    val alpha: Float,
    val blurDp: Float,
    val hideArtwork: Boolean,
)

/**
 * Sheet expand progress threshold above which the MiniPlayer's permanent thumbnail hides so the
 * pixel-aligned shared morphing cover takes over cleanly. Keeping the MiniPlayer cover visible
 * down to `p <= 0.003f` while the overlay shared cover stays mounted down to `p > 0.001f` provides
 * a zero-flash overlap handoff on collapse completion and avoids 1-frame composition lag.
 */
internal const val MINI_ARTWORK_HIDE_PROGRESS_THRESHOLD: Float = 0.003f

/**
 * Normalizes any MiniPlayer cover request to [CoverArtTier.THUMBNAIL_240] so it hits the exact
 * shared memory cache key without re-decoding.
 */
fun resolveMiniPlayerCoverRequest(request: SubsonicCoverRequest?): SubsonicCoverRequest? =
    request?.let { if (it.tier == CoverArtTier.THUMBNAIL_240) it else it.copy(tier = CoverArtTier.THUMBNAIL_240) }

fun computeMiniPlayerExpandMelt(
    sheetExpandProgress: Float,
    hideMiniArtworkForSharedTransition: Boolean = false,
    fadeEndProgress: Float = 0.18f,
    maxBlurDp: Float = 10f,
): AmMiniPlayerExpandMelt {
    val safeP = if (sheetExpandProgress.isFinite()) sheetExpandProgress.coerceIn(0f, 1f) else 0f
    // Drive thumbnail visibility strictly from the live draw-phase sheet expand progress with a
    // tiny safe overlap band (`<= 0.003f`), ignoring composition-lagged visibility booleans at rest.
    val hideArtwork = safeP > MINI_ARTWORK_HIDE_PROGRESS_THRESHOLD
    if (safeP <= 0.0001f) {
        return AmMiniPlayerExpandMelt(
            alpha = 1f,
            blurDp = 0f,
            hideArtwork = hideArtwork,
        )
    }
    val t = (safeP / fadeEndProgress.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
    return AmMiniPlayerExpandMelt(
        alpha = (1f - t).coerceIn(0f, 1f),
        blurDp = t * maxBlurDp.coerceAtLeast(0f),
        hideArtwork = hideArtwork,
    )
}

/** Hold duration on the minimized left tab circle before expanding into live lens scrubbing. */
internal const val HOLD_TO_EXPAND_DELAY_MS: Long = 160L

/** Rightward slide threshold (dp) on the minimized left tab circle to expand immediately. */
internal const val SLIDE_TO_EXPAND_THRESHOLD_DP: Float = 10f

/** Calm, graceful spring parameters for expanding the minimized tab circle into the full capsule. */
internal const val DOCK_CAPSULE_EXPAND_DAMPING: Float = 0.84f
internal const val DOCK_CAPSULE_EXPAND_STIFFNESS: Float = 145f

/**
 * Critically damped release spring for the tab lens `pressProgress` channel (`1f -> 0f`) so
 * finger release settles monotonically (~220ms) with zero negative undershoot and zero delayed
 * positive bounce back across the optical lens rest threshold.
 */
internal const val DOCK_PRESS_RELEASE_DAMPING: Float = 1.0f
internal const val DOCK_PRESS_RELEASE_STIFFNESS: Float = 220f

/** Responsive spring attack for engaging the refractive dock tab lens on press down. */
internal const val DOCK_LENS_ENGAGE_ATTACK_DAMPING: Float = 0.62f
internal const val DOCK_LENS_ENGAGE_ATTACK_STIFFNESS: Float = 420f

/**
 * Short-tap bloom parameters ensuring brief finger taps (where `ACTION_UP` arrives before the
 * press-down spring crosses full optical lens engagement) complete a crisp crystal-glass pulse
 * before decaying monotonically back to the resting translucent capsule mask.
 */
internal const val DOCK_TAP_LENS_PULSE_THRESHOLD: Float = 0.72f
internal const val DOCK_TAP_LENS_PULSE_PEAK: Float = 0.88f
internal const val DOCK_TAP_LENS_PULSE_DURATION_MS: Int = 65

/** Calibrated subtle outer dock capsule press swell (193/185 = 1.043x in reference video). */
internal const val DOCK_CONTAINER_PRESS_SCALE: Float = 1.045f

/**
 * Returns `true` when pointer down on the primary dock capsule should immediately engage the
 * refractive liquid-glass tab lens (expanded two-tab capsule only; collapsed single-icon states
 * stay on their circular press highlight until expanded into live scrubbing).
 */
internal fun shouldEngageDockLensOnPointerDown(
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
): Boolean = !startedMinimized && !startedSearchCollapsed

/**
 * Returns `true` when a clean non-dragged tap on the expanded primary dock capsule should run a
 * brief liquid-glass bloom pulse before critically damped release so short clicks show the same
 * refractive glass effect as press-and-drag scrubbing.
 */
internal fun shouldPulseDockTapLens(
    releasedCleanly: Boolean,
    hasDragged: Boolean,
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
    currentEngageProgress: Float,
    pulseThreshold: Float = DOCK_TAP_LENS_PULSE_THRESHOLD,
): Boolean {
    if (!releasedCleanly || hasDragged || startedMinimized || startedSearchCollapsed) return false
    val safeThreshold = if (pulseThreshold.isFinite()) pulseThreshold.coerceIn(0f, 1f) else DOCK_TAP_LENS_PULSE_THRESHOLD
    val safeProgress = if (currentEngageProgress.isFinite()) currentEngageProgress.coerceIn(0f, 1f) else 0f
    return safeProgress < safeThreshold
}

/**
 * Scales the short-tap liquid-glass bloom duration inversely with Motion Lab's [slowMotionFactor].
 */
internal fun computeDockTapPulseDurationMs(
    slowMotionFactor: Float,
    baseDurationMs: Int = DOCK_TAP_LENS_PULSE_DURATION_MS,
): Int {
    val safeBase = baseDurationMs.coerceAtLeast(16)
    val safeFactor = if (slowMotionFactor.isFinite()) slowMotionFactor.coerceIn(0.15f, 2.0f) else 1f
    return (safeBase / safeFactor).roundToInt().coerceIn(25, 450)
}

/**
 * Decides whether releasing a primary dock capsule interaction should invoke `onSelectTab`.
 *
 * - Expanded dock taps/releases always dispatch `onSelectTab(targetTab)`, including taps on the
 *   already-selected tab (enabling scroll-to-top / active-tab reselect actions).
 * - Search-collapsed return circle taps always dispatch `onSelectTab(targetTab)`.
 * - Minimized dock interactions expand the dock via `onExpandFromMinimized` without re-selecting
 *   the already-active tab, dispatching `onSelectTab` only when switching to a different tab or
 *   when no `onExpandFromMinimized` callback is provided.
 */
internal fun shouldDispatchPrimaryTabSelection(
    targetTab: AmTabDestination,
    selectedTab: AmTabDestination,
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
    hasExpandFromMinimizedCallback: Boolean,
): Boolean {
    if (startedSearchCollapsed || !startedMinimized) return true
    if (!hasExpandFromMinimizedCallback) return true
    return targetTab != selectedTab
}

/**
 * Computes the optical liquid-lens intensity `[0f, 1f]` for the bottom dock indicator.
 *
 * While the pointer is active, both press swell and drag velocity engage full optical refraction.
 * After release (`!isPointerActive`), velocity contribution is smoothly gated by distance to the
 * destination tab and a low-speed floor so spring settle micro-velocities can never re-ignite the
 * optical glass lens once it begins dissolving back into the resting mask.
 */
internal fun computeDockLensOpticalIntensity(
    pressProgress: Float,
    velocityTabsPerSec: Float,
    distanceToTarget: Float,
    isPointerActive: Boolean,
): Float {
    val press = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1f) else 0f
    val safeVel = if (velocityTabsPerSec.isFinite()) abs(velocityTabsPerSec) else 0f
    val rawGlide = (1.0 - exp((-safeVel / 3.8f).toDouble())).toFloat().coerceIn(0f, 1f)
    val glide = if (isPointerActive) {
        rawGlide * 0.82f
    } else {
        val safeDist = if (distanceToTarget.isFinite()) abs(distanceToTarget) else 0f
        val distGate = AmJellyPhysics.smoothstep((safeDist / 0.10f).coerceIn(0f, 1f))
        val velGate = AmJellyPhysics.smoothstep(((safeVel - 0.35f) / 1.15f).coerceIn(0f, 1f))
        rawGlide * 0.72f * distGate * velGate
    }
    return max(press, glide).coerceIn(0f, 1f)
}

/**
 * Reference-calibrated Dock & Split-Row geometry tokens shared across expanded (`54dp`) and
 * inline collapsed (`44dp`) states (proportional to 1260px reference @ typical 360–390dp Android).
 */
const val DOCK_COMPACT_ROW_HEIGHT_DP: Float = 44f
const val DOCK_HORIZONTAL_GAP_DP: Float = 7f
const val DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP: Float = 3f
const val DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP: Float = 8f
internal const val DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP: Float = 3.5f
internal const val DOCK_ACTIVE_PILL_VERTICAL_INSET_DP: Float = 3.5f
internal const val DOCK_TAB_ICON_SIZE_DP: Float = 22f
internal const val DOCK_TAB_ICON_LABEL_GAP_DP: Float = 2f
internal const val DOCK_TAB_LABEL_FONT_SIZE_SP: Float = 9f
internal const val DOCK_TAB_LABEL_LINE_HEIGHT_SP: Float = 10.5f
internal const val DOCK_COLLAPSED_ACTIVE_ICON_SIZE_DP: Float = 21.5f
internal const val DOCK_SEARCH_ICON_EXPANDED_SIZE_DP: Float = 21f
internal const val DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP: Float = 20f

/**
 * Minimum effective bottom navigation bar inset (`16.dp`) applied when the system gesture pill is
 * hidden (`WindowInsets.navigationBars` bottom `< 16.dp`), raising the floating bottom dock to a
 * comfortable floating clearance (`16.dp + 4.dp = 20.dp`) while preserving devices reporting
 * `>= 16.dp` (e.g. `16.dp`, `24.dp`, or 3-button `48.dp`) with zero extra pixels.
 */
const val HIDDEN_PILL_MIN_BOTTOM_INSET_DP: Float = 16f

/**
 * Resolves the effective bottom navigation bar inset in [Dp] for all coupled bottom-dock sites.
 * Returns [minInset] (`16.dp`) when the system reports a hidden or tiny navigation pill
 * (`rawNavigationBarBottom < minInset`), and returns [rawNavigationBarBottom] untouched otherwise.
 */
fun resolveEffectiveDockNavigationBarBottom(
    rawNavigationBarBottom: Dp,
    minInset: Dp = HIDDEN_PILL_MIN_BOTTOM_INSET_DP.dp,
): Dp {
    val safeRaw = if (rawNavigationBarBottom.value.isFinite()) {
        rawNavigationBarBottom.coerceAtLeast(0.dp)
    } else {
        0.dp
    }
    val safeMin = if (minInset.value.isFinite()) {
        minInset.coerceAtLeast(0.dp)
    } else {
        HIDDEN_PILL_MIN_BOTTOM_INSET_DP.dp
    }
    return maxOf(safeRaw, safeMin)
}

/**
 * Pixel overload of [resolveEffectiveDockNavigationBarBottom] for draw-phase scrim bounds and
 * MiniPlayer cold-start fallback math.
 */
fun resolveEffectiveDockNavigationBarBottomPx(
    rawNavigationBarBottomPx: Float,
    density: Float,
    minInsetDp: Float = HIDDEN_PILL_MIN_BOTTOM_INSET_DP,
): Float {
    val safeRaw = if (rawNavigationBarBottomPx.isFinite()) rawNavigationBarBottomPx.coerceAtLeast(0f) else 0f
    val safeDensity = if (density.isFinite()) density.coerceAtLeast(0f) else 0f
    val safeMinDp = if (minInsetDp.isFinite()) minInsetDp.coerceAtLeast(0f) else HIDDEN_PILL_MIN_BOTTOM_INSET_DP
    return maxOf(safeRaw, safeMinDp * safeDensity)
}

/**
 * Integer-pixel overload of [resolveEffectiveDockNavigationBarBottom] for IME lift calculation.
 */
fun resolveEffectiveDockNavigationBarBottomPx(
    rawNavigationBarBottomPx: Int,
    density: Float,
    minInsetDp: Float = HIDDEN_PILL_MIN_BOTTOM_INSET_DP,
): Int {
    val safeRaw = rawNavigationBarBottomPx.coerceAtLeast(0)
    val safeDensity = if (density.isFinite()) density.coerceAtLeast(0f) else 0f
    val safeMinDp = if (minInsetDp.isFinite()) minInsetDp.coerceAtLeast(0f) else HIDDEN_PILL_MIN_BOTTOM_INSET_DP
    return maxOf(safeRaw, (safeMinDp * safeDensity).roundToInt())
}

/**
 * Computes exact bottom clearance padding for [LocalAmBottomChromePadding].
 */
fun amBottomChromeHeight(
    showMiniPlayer: Boolean,
    navigationBarBottom: Dp,
    tabBarHeight: Dp = 54.dp,
    miniPlayerHeight: Dp = 44.dp,
    gap: Dp = 7.dp,
    bottomMargin: Dp = 10.dp,
    extraScrollBreathingRoom: Dp = 12.dp,
    isMinimizedOnScroll: Boolean = false,
): Dp {
    val chrome = when {
        isMinimizedOnScroll -> miniPlayerHeight
        showMiniPlayer -> tabBarHeight + gap + miniPlayerHeight
        else -> tabBarHeight
    }
    return navigationBarBottom + bottomMargin + chrome + extraScrollBreathingRoom
}
