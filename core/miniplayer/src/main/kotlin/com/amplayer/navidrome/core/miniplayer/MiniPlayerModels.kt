package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyDeformation
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Zero-recomposition reveal progress provider (`0f..1f`) for full-screen Now Playing content
 * during MiniPlayer <-> Now Playing morph transitions:
 * - `EXPANDING`: smoothly ramps `0f -> 1f` across mid-expansion (`p in [0.42f, 0.88f]`).
 * - `COLLAPSING`: cleanly exits `1f -> 0f` during the first half (`p in [0.94f, 0.52f]`).
 * - Settled expanded (non-morphing): always returns `1f`.
 */
val LocalMiniPlayerContentRevealProvider: ProvidableCompositionLocal<() -> Float> =
    staticCompositionLocalOf { { 1f } }

/**
 * Zero-recomposition visibility provider for the settled full-screen Now Playing artwork frame
 * (Hero cover or Compact header thumbnail) inside [UnifiedMiniPlayerHost]. Returns `null` when
 * rendered standalone so callers fall back to progress thresholds.
 */
val LocalMiniPlayerHeroArtworkVisibleProvider: ProvidableCompositionLocal<(() -> Boolean)?> =
    staticCompositionLocalOf { null }

/**
 * 1:1 calibrated layout, typography, icon-size, and tint invariants shared across
 * [MiniPlayerBar] (expanded & collapsed inline pill) and [UnifiedMiniPlayerHost].
 */
@Immutable
object MiniPlayerChromeSpec {
    /** Compact inline MiniPlayer pill height matching expanded MiniPlayer & side Dock circles (`44dp`). */
    const val COMPACT_BAR_HEIGHT_DP: Float = 44f

    /** Cover art square size (`30dp`) shared across both expanded & collapsed MiniPlayer states. */
    const val ARTWORK_SIZE_DP: Float = 30f

    /** Concentric leading horizontal padding (`12dp`) inside the full capsule endcap. */
    const val HORIZONTAL_START_PADDING_DP: Float = 12f

    /** Trailing horizontal padding (`12dp`) inside the full capsule endcap. */
    const val HORIZONTAL_END_PADDING_DP: Float = 12f

    /** Gap between cover artwork and title/artist column in expanded mode (`9.5dp`). */
    const val EXPANDED_ARTWORK_TEXT_GAP_DP: Float = 9.5f

    /** Gap between cover artwork and title/artist column in collapsed inline mode (`8.5dp`). */
    const val COMPACT_ARTWORK_TEXT_GAP_DP: Float = 8.5f

    /** Vertical spacing between title and artist lines (`0.5dp`) for tight optical grouping. */
    const val TITLE_ARTIST_GAP_DP: Float = 0.5f

    /** Title font size (`13sp`) and tight single-line height (`15.5sp`). */
    const val TITLE_FONT_SIZE_SP: Float = 13f
    const val TITLE_LINE_HEIGHT_SP: Float = 15.5f

    /** Artist font size (`11.5sp`) and tight single-line height (`14sp`). */
    const val ARTIST_FONT_SIZE_SP: Float = 11.5f
    const val ARTIST_LINE_HEIGHT_SP: Float = 14f

    /**
     * Bounded effective font-scale range inside the fixed `44dp` MiniPlayer capsule so system
     * font-size scaling stays legible without overflowing the capsule or pushing the artist line
     * into the bottom border.
     */
    const val MIN_TEXT_FONT_SCALE: Float = 0.85f
    const val MAX_TEXT_FONT_SCALE: Float = 1.15f

    /**
     * Alignment top-ratio (`0.25f`) paired with [LineHeightStyle.Mode.Tight] and
     * [LineHeightStyle.Trim.Both]. When CJK fallback font metrics exceed the target `lineHeight`,
     * trimming `75%` from the tall CJK ascent headroom and `25%` from descent centers CJK glyphs
     * cleanly while keeping `>= 0.226em` descent so Latin descenders (`g/y/p/q/j`) never clip.
     */
    const val LINE_HEIGHT_TOP_RATIO: Float = 0.25f

    val TextPlatformStyle: PlatformTextStyle = PlatformTextStyle(includeFontPadding = false)

    val TextLineHeightStyle: LineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment(topRatio = LINE_HEIGHT_TOP_RATIO),
        trim = LineHeightStyle.Trim.Both,
        mode = LineHeightStyle.Mode.Tight,
    )

    /** Fading marquee edge width in expanded (`10dp`) and collapsed inline (`12dp`) modes. */
    const val EXPANDED_EDGE_FADE_DP: Float = 10f
    const val COMPACT_EDGE_FADE_DP: Float = 12f

    /**
     * Action button hit-target width (`34dp`) and full bar hit height (`44dp`),
     * while visual icons remain `20dp` (Play/Pause) and `24dp` (Skip Next).
     */
    const val ACTION_BUTTON_SIZE_DP: Float = 34f
    const val ACTION_BUTTON_HIT_HEIGHT_DP: Float = COMPACT_BAR_HEIGHT_DP
    const val PLAY_PAUSE_ICON_SIZE_DP: Float = 20f
    const val SKIP_NEXT_ICON_SIZE_DP: Float = 24f

    /** Gap between text column and Play/Pause button (`4dp`). */
    const val TEXT_TO_CONTROLS_GAP_DP: Float = 4f

    /** Gap between Play/Pause and Skip Next buttons in expanded mode (`5dp`). */
    const val PLAY_TO_NEXT_GAP_DP: Float = 5f

    fun artworkToTextGapDp(compactMode: Boolean): Float =
        if (compactMode) COMPACT_ARTWORK_TEXT_GAP_DP else EXPANDED_ARTWORK_TEXT_GAP_DP

    fun edgeFadeWidthDp(compactMode: Boolean): Float =
        if (compactMode) COMPACT_EDGE_FADE_DP else EXPANDED_EDGE_FADE_DP

    /**
     * Clamps [systemFontScale] to [[MIN_TEXT_FONT_SCALE], [MAX_TEXT_FONT_SCALE]] inside the fixed
     * `44dp` capsule, falling back to `1f` for non-finite inputs.
     */
    fun resolveTextFontScale(systemFontScale: Float): Float {
        if (!systemFontScale.isFinite() || systemFontScale <= 0f) return 1f
        return systemFontScale.coerceIn(MIN_TEXT_FONT_SCALE, MAX_TEXT_FONT_SCALE)
    }

    /**
     * Resolves the MiniPlayer title [TextStyle] from [baseStyle], preserving active custom fonts
     * and letter spacing while enforcing tight single-line metrics across CJK and Latin scripts.
     */
    fun resolveTitleTextStyle(baseStyle: TextStyle): TextStyle = baseStyle.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = TITLE_FONT_SIZE_SP.sp,
        lineHeight = TITLE_LINE_HEIGHT_SP.sp,
        platformStyle = TextPlatformStyle,
        lineHeightStyle = TextLineHeightStyle,
    )

    /**
     * Resolves the MiniPlayer artist [TextStyle] from [baseStyle], preserving active custom fonts
     * and letter spacing while enforcing tight single-line metrics across CJK and Latin scripts.
     */
    fun resolveArtistTextStyle(baseStyle: TextStyle): TextStyle = baseStyle.copy(
        fontWeight = FontWeight.Normal,
        fontSize = ARTIST_FONT_SIZE_SP.sp,
        lineHeight = ARTIST_LINE_HEIGHT_SP.sp,
        platformStyle = TextPlatformStyle,
        lineHeightStyle = TextLineHeightStyle,
    )

    /**
     * Computes the nominal vertical height (dp) of the MiniPlayer title/artist stack at
     * [systemFontScale] after applying the fixed-capsule font-scale bounds.
     */
    fun computeNominalTextStackHeightDp(
        systemFontScale: Float,
        showArtist: Boolean,
    ): Float {
        val scale = resolveTextFontScale(systemFontScale)
        val titleHeight = TITLE_LINE_HEIGHT_SP * scale
        return if (showArtist) {
            titleHeight + TITLE_ARTIST_GAP_DP + ARTIST_LINE_HEIGHT_SP * scale
        } else {
            titleHeight
        }
    }

    /** Both expanded and collapsed MiniPlayer render artist text whenever non-blank. */
    fun shouldShowArtist(artist: String, compactMode: Boolean): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val keepModeParam = compactMode
        return artist.isNotBlank()
    }

    /** Collapsed inline MiniPlayer hides the Skip Next button to keep a single Play/Pause control. */
    fun shouldShowNextButton(compactMode: Boolean): Boolean = !compactMode

    /**
     * Resolves the tint for the rightmost Skip Next (`>>`) icon.
     *
     * Always uses full [labelPrimary] regardless of [hasNext] so playing a single-track queue
     * or standalone song never fades the rightmost icon to dim quaternary gray.
     */
    fun resolveNextIconTint(labelPrimary: Color, hasNext: Boolean): Color {
        @Suppress("UNUSED_VARIABLE")
        val keepHasNextParam = hasNext
        return labelPrimary
    }

    /**
     * Keeps the Skip Next button enabled across all queue lengths (matching Now Playing transport
     * controls; the playback controller safely handles single-track / Repeat / Autoplay semantics).
     */
    fun isNextButtonEnabled(hasNext: Boolean): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val keepHasNextParam = hasNext
        return true
    }

    /** Full trailing footprint (dp) occupied by the `5dp` gap + `34dp` Skip Next button. */
    const val NEXT_SLOT_FULL_WIDTH_DP: Float = PLAY_TO_NEXT_GAP_DP + ACTION_BUTTON_SIZE_DP

    /** Hidden scale floor for the Skip Next icon exit/enter transition (aligned with Mochi blur-replace). */
    const val NEXT_BUTTON_HIDDEN_SCALE: Float = 0.78f

    /** Maximum subtle blur radius (dp) for Mochi-aligned Skip Next dissolve (zero at rest). */
    const val NEXT_BUTTON_MAX_BLUR_DP: Float = 3f

    /** Collapse progress above which the collapsed Skip Next slot unmounts cleanly at `0px` / `0f` alpha. */
    const val NEXT_BUTTON_UNMOUNT_PROGRESS: Float = 0.995f

    /** Collapse progress below which the Skip Next button accepts taps. */
    const val NEXT_BUTTON_INTERACTIVE_MAX_PROGRESS: Float = 0.25f

    /**
     * Continuous, zero-jump internal chrome state for [MiniPlayerBar] across dock scroll-collapse
     * (`collapseProgress = 0f` regular stacked bar → `1f` inline compact bar) and restore:
     * - Artwork stays crisp `30dp x 30dp` (1:1 aspect ratio, zero horizontal stretch).
     * - Title & artist stay at constant `1:1` scale (`titleScale = 1f`, `titleVerticalOffsetDp = 0f`)
     *   with zero font-size pop or vertical jump.
     * - Artwork-to-text gap (`9.5dp -> 8.5dp`) and right marquee fade (`10dp -> 12dp`) interpolate
     *   continuously with `collapseProgress`.
     * - Trailing Skip Next slot width shrinks linearly (`1f - p`) in exact lockstep with the outer
     *   capsule width so the title/artist viewport narrows monotonically with zero mid-collapse
     *   re-widening, while Skip Next opacity & scale fade cleanly (`0.08..0.52`) before the slot
     *   narrows past the icon width (Mochi `FadeOut` / `Replace` choreography).
     */
    private val EXPANDED_REST_COLLAPSE_CHROME = MiniPlayerCollapseChromeState(
        collapseProgress = 0f,
        artworkSizeDp = ARTWORK_SIZE_DP,
        artworkCornerDp = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP,
        artworkToTextGapDp = EXPANDED_ARTWORK_TEXT_GAP_DP,
        edgeFadeWidthDp = EXPANDED_EDGE_FADE_DP,
        titleScale = 1f,
        titleVerticalOffsetDp = 0f,
        artistAlpha = 1f,
        nextButtonWidthFraction = 1f,
        nextButtonAlpha = 1f,
        nextButtonScale = 1f,
        nextButtonBlurDp = 0f,
        isNextButtonMounted = true,
        isNextButtonInteractive = true,
    )

    private val COMPACT_REST_COLLAPSE_CHROME = MiniPlayerCollapseChromeState(
        collapseProgress = 1f,
        artworkSizeDp = ARTWORK_SIZE_DP,
        artworkCornerDp = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP,
        artworkToTextGapDp = COMPACT_ARTWORK_TEXT_GAP_DP,
        edgeFadeWidthDp = COMPACT_EDGE_FADE_DP,
        titleScale = 1f,
        titleVerticalOffsetDp = 0f,
        artistAlpha = 1f,
        nextButtonWidthFraction = 0f,
        nextButtonAlpha = 0f,
        nextButtonScale = NEXT_BUTTON_HIDDEN_SCALE,
        nextButtonBlurDp = 0f,
        isNextButtonMounted = false,
        isNextButtonInteractive = false,
    )

    fun computeCollapseChrome(collapseProgress: Float): MiniPlayerCollapseChromeState {
        val p = if (collapseProgress.isFinite()) collapseProgress.coerceIn(0f, 1f) else 0f
        if (p <= 0f) return EXPANDED_REST_COLLAPSE_CHROME
        if (p >= 1f) return COMPACT_REST_COLLAPSE_CHROME
        val nextFadeOutT = ((p - 0.08f) / 0.44f).coerceIn(0f, 1f)
        val nextAlpha = (1f - AmJellyPhysics.smoothstep(nextFadeOutT)).coerceIn(0f, 1f)
        val nextScale = lerp(NEXT_BUTTON_HIDDEN_SCALE, 1f, nextAlpha)
        val nextBlurDp = if (nextAlpha in 0.02f..0.98f) (1f - nextAlpha) * NEXT_BUTTON_MAX_BLUR_DP else 0f
        return MiniPlayerCollapseChromeState(
            collapseProgress = p,
            artworkSizeDp = ARTWORK_SIZE_DP,
            artworkCornerDp = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP,
            artworkToTextGapDp = lerp(EXPANDED_ARTWORK_TEXT_GAP_DP, COMPACT_ARTWORK_TEXT_GAP_DP, p),
            edgeFadeWidthDp = lerp(EXPANDED_EDGE_FADE_DP, COMPACT_EDGE_FADE_DP, p),
            titleScale = 1f,
            titleVerticalOffsetDp = 0f,
            artistAlpha = 1f,
            nextButtonWidthFraction = (1f - p).coerceIn(0f, 1f),
            nextButtonAlpha = nextAlpha,
            nextButtonScale = nextScale,
            nextButtonBlurDp = nextBlurDp,
            isNextButtonMounted = p < NEXT_BUTTON_UNMOUNT_PROGRESS,
            isNextButtonInteractive = p < NEXT_BUTTON_INTERACTIVE_MAX_PROGRESS,
        )
    }

    /**
     * Computes the exact live title/artist viewport width (dp) inside a MiniPlayer capsule of width
     * [capsuleWidthDp] at [collapseProgress]. Because capsule width, artwork-to-text gap, and Skip
     * Next slot width all progress linearly with `collapseProgress`, the resulting text viewport
     * shrinks monotonically across `0f..1f` with zero discrete jumps.
     */
    fun computeTextViewportWidthDp(
        capsuleWidthDp: Float,
        collapseProgress: Float,
    ): Float {
        if (!capsuleWidthDp.isFinite()) return 0f
        val chrome = computeCollapseChrome(collapseProgress)
        val fixedOverhead = HORIZONTAL_START_PADDING_DP +
            chrome.artworkSizeDp +
            chrome.artworkToTextGapDp +
            TEXT_TO_CONTROLS_GAP_DP +
            ACTION_BUTTON_SIZE_DP +
            HORIZONTAL_END_PADDING_DP
        val nextSlotWidth = NEXT_SLOT_FULL_WIDTH_DP * chrome.nextButtonWidthFraction
        return (capsuleWidthDp - fixedOverhead - nextSlotWidth).coerceAtLeast(0f)
    }
}

/**
 * Continuous per-frame internal chrome metrics for [MiniPlayerBar] during dock collapse & restore.
 */
@Immutable
data class MiniPlayerCollapseChromeState(
    val collapseProgress: Float,
    val artworkSizeDp: Float,
    val artworkCornerDp: Float,
    val artworkToTextGapDp: Float,
    val edgeFadeWidthDp: Float,
    val titleScale: Float,
    val titleVerticalOffsetDp: Float,
    val artistAlpha: Float,
    val nextButtonWidthFraction: Float,
    val nextButtonAlpha: Float,
    val nextButtonScale: Float,
    val nextButtonBlurDp: Float = 0f,
    val isNextButtonMounted: Boolean,
    val isNextButtonInteractive: Boolean,
)

/**
 * Immutable render payload for [MiniPlayerBar] and [UnifiedMiniPlayerHost].
 */
@Immutable
data class MiniPlayerUiData(
    val title: String,
    val artist: String,
    val coverRequest: SubsonicCoverRequest?,
    val isPlaying: Boolean,
    val isBuffering: Boolean = false,
    val hasNext: Boolean = true,
)

/**
 * Active morph direction governing asymmetric Expand vs Collapse curves.
 */
enum class MiniPlayerMorphDirection {
    EXPANDING,
    COLLAPSING,
}

/**
 * Resolved target artwork anchor in full-screen Now Playing (Hero cover or Lyrics/Queue compact cover).
 */
@Immutable
data class MiniPlayerSharedTarget(
    val rect: Rect,
    val settledScale: Float,
    val settledVisualCornerDp: Float,
)

/**
 * Pure GPU translation and strictly uniform scale (`scaleX == scaleY == scale`) positioning a
 * natural-aspect artwork surface inside a clipped [MiniPlayerMorphFrame.artworkRect] window with
 * zero horizontal or vertical stretching on any frame.
 */
@Immutable
data class MiniPlayerArtworkTransform(
    val translationX: Float,
    val translationY: Float,
    val scale: Float,
)

/**
 * Immutable 120Hz geometry & visual cross-fade state for a single frame of the unified
 * MiniPlayer <-> Full-Screen Now Playing container morph.
 */
@Immutable
data class MiniPlayerMorphFrame(
    /** Clipped unified container rectangle in overlay root coordinates. */
    val containerRect: Rect,
    /** Hardware rounded-corner radius (px) of the unified morphing container. */
    val containerCornerRadiusPx: Float,
    /** Outer boundary jelly cue (NEVER applied to HeroArtwork or NowPlaying content). */
    val containerJelly: AmJellyDeformation,
    /** Album cover artwork rectangle in overlay root coordinates, strictly INSIDE [containerRect]. */
    val artworkRect: Rect,
    /** Visual corner radius (dp) of the morphing artwork. */
    val artworkCornerDp: Float,
    /** Soft shadow elevation (dp) under the morphing artwork. */
    val artworkShadowDp: Float,
    /** Alpha `[0f, 1f]` of the backdrop dim scrim behind the expanding player. */
    val scrimAlpha: Float,
    /** Alpha `[0f, 1f]` of the morph container's own glass/gradient veil (crossfades out cleanly at rest). */
    val morphSurfaceAlpha: Float,
    /** Alpha `[0f, 1f]` of the MiniPlayer header chrome inside the morphing container. */
    val miniChromeAlpha: Float,
    /** Alpha `[0f, 1f]` of the full-screen Now Playing background inside the container. */
    val fullBackgroundAlpha: Float,
    /** Alpha `[0f, 1f]` of the full-screen Now Playing foreground controls. */
    val fullContentAlpha: Float,
    /** Whether the unified morph artwork should be painted on this frame. */
    val isMorphArtworkVisible: Boolean,
    /** Whether the settled Hero artwork underneath is ready to reveal on this frame. */
    val isHeroArtworkVisible: Boolean,
    /** Whether the unified container should clip to [containerRect] + [containerCornerRadiusPx]. */
    val clipContainer: Boolean,
)

/**
 * Per-frame optical state for [UnifiedMiniPlayerHost]'s Liquid Glass vessel layer.
 *
 * Invariant: [sampleBackdrop] is `true` and [vesselLayerAlpha] is `1f` for every frame where
 * [MiniPlayerMorphFrame.fullBackgroundAlpha] is `< 1f`, ensuring live backdrop sampling, blur, and
 * vibrancy are already engaged behind the opaque Now Playing layer before the crossfade begins.
 */
@Immutable
data class MiniPlayerVesselOpticalState(
    val sampleBackdrop: Boolean,
    val vesselLayerAlpha: Float,
    val lensWeight: Float,
    val highlightWeight: Float,
)

/**
 * Shared resting Liquid Glass fill and fallback tokens used identically by [MiniPlayerBar] and
 * [UnifiedMiniPlayerHost] so the `p = 0f` handoff is pixel-identical on both hardware backdrop
 * (API 33+) and fallback (API 29–32 / no-backdrop) pipelines.
 */
@Immutable
data class MiniPlayerRestingGlassTokens(
    val backdropFill: Color,
    val fallbackBaseTint: Color,
    val fallbackFill: Color,
    val fallbackBorderTop: Color,
    val fallbackBorderBottom: Color,
)

/**
 * Expand-melt visual feedback on the resting [MiniPlayerBar] when interactive drag begins.
 */
@Immutable
data class MiniPlayerExpandMelt(
    val alpha: Float,
    val blurDp: Float,
    val hideArtwork: Boolean,
)

/**
 * Callbacks bridging a stationary long-press on [MiniPlayerBar] into a zero-lift drag-to-select
 * floating context menu hosted by the caller (`:app`), keeping `:core:miniplayer` decoupled from
 * `:core:liquidmenu` and `:core:contextmenu`.
 */
@Immutable
data class MiniPlayerLongPressMenuCallbacks(
    val onLongPressStart: (anchorBoundsInRoot: Rect, pointerInRoot: Offset) -> Unit,
    val onDragMove: (pointerInRoot: Offset) -> Unit,
    val onDragEnd: (pointerInRoot: Offset) -> Unit,
    val onDragCancel: () -> Unit,
)

/**
 * Resolved gesture axis for [MiniPlayerBar]'s container-level drag/swipe arbiter.
 */
internal enum class MiniPlayerDragAxis {
    UNDECIDED,
    HORIZONTAL_TRACK_SWIPE,
    VERTICAL_SHEET_DRAG,
    LONG_PRESS_MENU,
    CONSUMED_BY_CHILD,
}

/**
 * Pure Kotlin gesture arbitration helpers ensuring [MiniPlayerBar] and child `LiquidButtonGesture`
 * buttons share identical `viewConfiguration.touchSlop` semantics and never simultaneously fire
 * glass-drag + track-skip/expand, while swallowing stray taps in the `5dp` button gap and gating
 * stationary `320ms` long-press menu activation cleanly against drags.
 */
internal object MiniPlayerGestureArbitration {
    const val HORIZONTAL_AXIS_SLOPE_RATIO: Float = 1.15f
    const val HOLD_LONG_PRESS_DELAY_MS: Long = 320L

    fun shouldTriggerHoldLongPress(
        currentAxis: MiniPlayerDragAxis,
        hasLongPressCallbacks: Boolean,
        isConsumed: Boolean,
        inActionControlsArea: Boolean,
        maxDistFromDownPx: Float,
        touchSlopPx: Float,
        elapsedMs: Long,
    ): Boolean {
        if (!hasLongPressCallbacks) return false
        if (currentAxis != MiniPlayerDragAxis.UNDECIDED) return false
        if (isConsumed || inActionControlsArea) return false
        val safeSlop = touchSlopPx.coerceAtLeast(1f)
        if (!maxDistFromDownPx.isFinite() || maxDistFromDownPx >= safeSlop) return false
        return elapsedMs >= HOLD_LONG_PRESS_DELAY_MS
    }

    fun resolveParentAxis(
        currentAxis: MiniPlayerDragAxis,
        isConsumed: Boolean,
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        canDragVertically: Boolean,
    ): MiniPlayerDragAxis {
        if (currentAxis == MiniPlayerDragAxis.UNDECIDED && isConsumed) {
            return MiniPlayerDragAxis.CONSUMED_BY_CHILD
        }
        if (currentAxis != MiniPlayerDragAxis.UNDECIDED) {
            return currentAxis
        }
        val safeSlop = touchSlopPx.coerceAtLeast(1f)
        val dist = hypot(totalDxPx.toDouble(), totalDyPx.toDouble()).toFloat()
        if (!dist.isFinite() || dist < safeSlop) {
            return MiniPlayerDragAxis.UNDECIDED
        }
        return when {
            abs(totalDxPx) > abs(totalDyPx) * HORIZONTAL_AXIS_SLOPE_RATIO -> {
                MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE
            }
            canDragVertically -> {
                MiniPlayerDragAxis.VERTICAL_SHEET_DRAG
            }
            else -> MiniPlayerDragAxis.UNDECIDED
        }
    }

    fun shouldSwallowControlsGapTapOnUp(
        isConsumed: Boolean,
        maxDistFromDownPx: Float,
        touchSlopPx: Float,
    ): Boolean {
        if (isConsumed) return false
        val safeSlop = touchSlopPx.coerceAtLeast(1f)
        return maxDistFromDownPx.isFinite() && maxDistFromDownPx < safeSlop
    }
}
