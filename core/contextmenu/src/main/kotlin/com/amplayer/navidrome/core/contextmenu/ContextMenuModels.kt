package com.amplayer.navidrome.core.contextmenu

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Single action item inside an iOS 26 Liquid Glass context menu.
 *
 * Supports optional secondary [subtitle] (e.g. `"1.0x"`, `"关闭"`, album or artist name), trailing
 * disclosure chevron ([showChevron]), logical section grouping via [groupId] (consecutive items
 * with different `groupId` values are separated by an inset translucent hairline divider), and
 * optional toggle/active highlight state ([isActive] / [activeTint]).
 */
@Immutable
data class AmContextMenuAction(
    val id: String,
    val label: String,
    val icon: ImageVector? = null,
    val isDestructive: Boolean = false,
    val subtitle: String? = null,
    val showChevron: Boolean = false,
    val groupId: Int = 0,
    val isActive: Boolean = false,
    val activeTint: Color? = null,
    val testTag: String? = null,
)

/**
 * Optional preview header metadata shown at the top of the Liquid Glass context menu panel.
 * Song and Album more menus pass `header = null` to open directly with the 3-column quick-action row.
 */
@Immutable
data class AmContextMenuHeader(
    val title: String,
    val subtitle: String = "",
    val coverRequest: SubsonicCoverRequest? = null,
)

/**
 * Presentation style for a floating album preview card rendered above the Liquid Glass context menu.
 */
enum class AmContextMenuAlbumPreviewStyle {
    /** Standard square artwork inset inside an elevated card frame with bottom title/subtitle footer. */
    FRAMED_SQUARE,

    /** Full-bleed portrait/editorial hero card lifting directly from its carousel slot with zero inset or aspect jump. */
    FULL_BLEED_HERO,

    /** Prominent Home square-card preview (~85%W outer frame, 16dp inset, 20dp menu gap, ~70% menu width). */
    HOME_PROMINENT_SQUARE,
}

/**
 * Floating album preview card metadata rendered above the Liquid Glass context menu when
 * long-pressing an album card or list row.
 *
 * Pass the source card's exact [SubsonicCoverRequest] (including `CoverArtTier`) so the floating
 * preview resolves the already-decoded bitmap synchronously from Coil's memory cache on Frame 0.
 *
 * [onPreviewClick] receives the floating preview card's exact live inner-artwork bounds in root
 * coordinates at tap time and returns `true` when it hands off directly to a shared-element album
 * zoom transition (or `false` for non-zoom navigation).
 */
@Immutable
data class AmContextMenuAlbumPreview(
    val title: String,
    val subtitle: String,
    val coverRequest: SubsonicCoverRequest?,
    val sourceArtworkBoundsInRoot: Rect? = null,
    val liftedSourceBoundsInRoot: Rect? = null,
    val sourceCornerRadiusDp: Float = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
    val onPreviewClick: ((liveArtworkBoundsInRoot: Rect) -> Boolean)? = null,
    val style: AmContextMenuAlbumPreviewStyle = AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
    val artworkAspectRatio: Float = 1f,
    val openStartPressScale: Float = 1f,
    val customCoverFilePath: String? = null,
    val heroOverlayContent: (
        @Composable BoxScope.(
            painter: Painter?,
            flightProgress: () -> Float,
            chromeDissolveAlpha: () -> Float,
        ) -> Unit
    )? = null,
)

/**
 * Active request snapshot held by [AmContextMenuState].
 *
 * Supports optional compact [header] (`null` for direct quick-action + grouped list layout),
 * optional floating [albumPreview] card above the detached menu, optional 3-column top
 * quick-action strip ([quickActions]), grouped vertical action rows ([actions]), optional
 * [anchorBoundsInRoot] for anchored droplet expansion out of a trigger button, optional
 * [isDarkSurface] / [ambientPalette] overrides, and optional [backdrop] override so menus opened
 * over full-screen overlays (such as Now Playing) refract the overlay's own live backdrop.
 */
@Immutable
data class AmContextMenuRequest(
    val header: AmContextMenuHeader? = null,
    val promptTitle: String? = null,
    val actions: ImmutableList<AmContextMenuAction>,
    val quickActions: ImmutableList<AmContextMenuAction> = persistentListOf(),
    val anchorYFraction: Float = 0.45f,
    val anchorBoundsInRoot: Rect? = null,
    val anchorId: String? = null,
    val isDarkSurface: Boolean? = null,
    val ambientPalette: ArtworkPalette? = null,
    val backdrop: LiquidBackdrop? = null,
    val transition: JellyOverlayTransition? = null,
    val preferredWidthDp: Float = AM_CONTEXT_MENU_WIDTH_DP,
    val cornerRadiusDp: Float = AM_CONTEXT_MENU_CORNER_RADIUS_DP,
    val anchorGapDp: Float = 0f,
    val verticalPreference: LiquidMenuVerticalPreference = LiquidMenuVerticalPreference.PREFER_BELOW,
    val hideTriggerSource: Boolean = true,
    val panelTestTag: String? = null,
    val albumPreview: AmContextMenuAlbumPreview? = null,
    val onAction: (AmContextMenuAction) -> Unit,
) {
    /**
     * Resolves an action across both [quickActions] and [actions] by stable [targetId].
     */
    fun findActionById(targetId: String): AmContextMenuAction? =
        quickActions.firstOrNull { it.id == targetId }
            ?: actions.firstOrNull { it.id == targetId }

    /**
     * Builds the [LiquidMenuAnchor] geometry descriptor consumed by `:core:liquidmenu`.
     */
    fun toLiquidMenuAnchor(): LiquidMenuAnchor = LiquidMenuAnchor(
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorYFraction = anchorYFraction,
        preferredWidthDp = preferredWidthDp,
        cornerRadiusDp = cornerRadiusDp,
        anchorGapDp = anchorGapDp,
        anchorId = anchorId,
        verticalPreference = verticalPreference,
        hideTriggerSource = hideTriggerSource,
    )
}

/** Resting inner-artwork corner radius (`10.dp`) of the floating album preview card. */
const val AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP: Float = 10f

/** Resting outer corner radius (`20.dp`) of the lifted floating album preview card. */
const val AM_CONTEXT_MENU_PREVIEW_CARD_CORNER_DP: Float = 20f

/** Standard iOS 26 context menu panel width (`254.dp`). */
const val AM_CONTEXT_MENU_WIDTH_DP: Float = 254f

/** Outer G2 continuous squircle corner radius aligned with Mochi `Ios27Menu` (`32.dp`). */
const val AM_CONTEXT_MENU_CORNER_RADIUS_DP: Float = 32f

/** Concentric inner wall inset (`10.dp`), giving `32 - 10 = 22.dp` inner tile/row highlight radius. */
const val AM_CONTEXT_MENU_INNER_INSET_DP: Float = 10f

/** Height of each tile in the 3-column horizontal quick-action strip (`58.dp`). */
const val AM_CONTEXT_MENU_QUICK_TILE_HEIGHT_DP: Float = 58f

/** Concentric sliding-pill corner radius for quick-action tiles (`22.dp`). */
const val AM_CONTEXT_MENU_QUICK_TILE_CORNER_RADIUS_DP: Float = 22f

/** Concentric sliding-pill corner radius for grouped vertical menu rows (`22.dp`). */
const val AM_CONTEXT_MENU_ROW_HIGHLIGHT_CORNER_RADIUS_DP: Float = 22f

/** Height of a single-line vertical menu row (`46.dp`). */
const val AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP: Float = 46f

/** Height of a two-line vertical menu row with subtitle (`58.dp`). */
const val AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP: Float = 58f

/** Below this progress threshold, quantized blur radius clears cleanly to zero. */
const val AM_CONTEXT_MENU_BLUR_CLEAR_THRESHOLD: Float = 0.005f

/**
 * Clamped viewport placement and `TransformOrigin` fractions computed for an anchored context menu.
 */
@Immutable
data class AmAnchoredMenuPlacement(
    val offsetX: Int,
    val offsetY: Int,
    val flipUpward: Boolean,
    val transformOriginX: Float,
    val transformOriginY: Float,
)

/**
 * Elastic deformation output for the vertical draggable Liquid Glass slider inside the menu list.
 */
@Immutable
data class AmContextMenuSliderDeformation(
    val scaleX: Float,
    val scaleY: Float,
    val highlightBoost: Float,
)

/**
 * Variable-height grouped row geometry inside the context menu action list.
 * All coordinates are relative to the action list container (including vertical padding).
 */
@Immutable
data class AmContextMenuRowMetrics(
    val rowTopsPx: FloatArray,
    val rowHeightsPx: FloatArray,
    val dividerBeforeIndex: BooleanArray,
    val dividerCenterYsPx: FloatArray,
    val totalHeightPx: Float,
    val topBottomPaddingPx: Float,
) {
    val rowCount: Int get() = rowTopsPx.size

    fun rowCenterY(index: Int): Float =
        if (index in rowTopsPx.indices) rowTopsPx[index] + rowHeightsPx[index] * 0.5f else 0f
}

/**
 * Continuous vertical tracking state for the floating Liquid Glass selection lens block.
 */
@Immutable
data class AmContextMenuSliderGeometry(
    val topYPx: Float,
    val heightPx: Float,
    val centerYPx: Float,
    val overscrollPx: Float,
)

/**
 * Exaggerated dock-style Liquid Glass lens deformation computed for the active floating
 * selection block while pressed, gliding, or settling with jelly inertia.
 */
@Immutable
data class AmContextMenuLensDeformation(
    val scaleX: Float,
    val scaleY: Float,
    val liquidIntensity: Float,
    val highlightBoost: Float,
    val chromaticBoost: Float,
    val highlightAngleDeg: Float,
)

/**
 * Whole-card jelly coupling output for elastic container dynamics.
 */
@Immutable
data class AmContextMenuCardJelly(
    val translationXPx: Float = 0f,
    val translationYPx: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0.5f,
    val rotationXDeg: Float = 0f,
    val rotationYDeg: Float = 0f,
)

/**
 * Per-row local jelly follow output driven at 120Hz in `graphicsLayer`.
 */
@Immutable
data class AmContextMenuRowJelly(
    val translationYPx: Float = 0f,
    val translationXPx: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val alphaBoost: Float = 0f,
)

/**
 * Dynamic translucent Liquid Glass surface & typography tokens for [AmContextMenuHost] panels,
 * computed via [DynamicGlassTint] to adapt contrast and tint to the active surface.
 */
@Immutable
data class AmContextMenuSurfaceTokens(
    val cardTopFill: Color,
    val cardBottomFill: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val destructive: Color,
    val dividerColor: Color,
)

/**
 * Resolves harmonized backdrop-aware Liquid Glass surface and typography tokens for the context
 * menu panel.
 */
fun resolveAmContextMenuSurfaceTokens(
    isDarkSurface: Boolean,
    ambientPalette: ArtworkPalette? = null,
    glassPalette: LiquidGlassPalette? = ambientPalette?.toLiquidGlassPalette(),
): AmContextMenuSurfaceTokens {
    val dynamic = DynamicGlassTint.resolve(
        role = GlassSurfaceRole.CONTEXT_MENU,
        palette = glassPalette,
        isDarkSurface = isDarkSurface,
    )
    return AmContextMenuSurfaceTokens(
        cardTopFill = dynamic.primaryFill,
        cardBottomFill = dynamic.secondaryFill,
        borderTop = dynamic.borderTop,
        borderBottom = dynamic.borderBottom,
        labelPrimary = dynamic.labelPrimary,
        labelSecondary = dynamic.labelSecondary,
        labelTertiary = dynamic.labelTertiary,
        destructive = dynamic.destructive,
        dividerColor = dynamic.dividerColor,
    )
}
