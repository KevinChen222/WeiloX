package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiToastColors
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.MochiToastState
import ui.feice.mochi.basic.rememberMochiToastState

/**
 * Semantic category of a Dynamic Island toast shown via [WeiloToastController].
 */
enum class WeiloToastKind {
    Info,
    Success,
    Error,
    ServerSwitch,
    Custom,
}

/**
 * Immutable record describing the latest toast payload submitted to [WeiloToastController].
 */
@Immutable
data class WeiloToastRecord(
    val kind: WeiloToastKind,
    val title: String,
    val subtitle: String?,
    val durationMillis: Long,
    val sequence: Long,
    val hasCustomIcon: Boolean = false,
    val hasOnClick: Boolean = false,
)

/**
 * Resolves Dynamic Island pill colors for [WeiloMochiToastHost] across Light, Dark, and
 * [com.amplayer.navidrome.core.designsystem.theme.AmThemeMode.OLED_BLACK]:
 * - Light: dark iOS Dynamic Island pill (`#1C1C1E`) with pure white foreground.
 * - Dark: elevated dark pill (`#2C2C2E`) with crisp white foreground.
 * - OLED Black: elevated OLED pill (`#16161A`) subtly lifted above `#000000` canvas and `#0C0C0E` cards.
 */
fun resolveWeiloMochiToastColors(amColors: AmColors): MochiToastColors {
    val container = when {
        amColors.isOled -> WeiloOledCardElevatedColor
        amColors.isDark -> AmDarkColors.surfaceElevated
        else -> AmDarkColors.surfaceCard
    }
    val content = Color.White
    val secondary = if (amColors.isDark) {
        Color(0xFFEBEBF5).copy(alpha = 0.74f)
    } else {
        Color.White.copy(alpha = 0.78f)
    }
    return MochiToastColors(
        container = container,
        content = content,
        secondary = secondary,
        glow = Color.White.copy(alpha = 0.22f),
    )
}

/**
 * Remembers theme-aligned [MochiToastColors] for [WeiloMochiToastHost].
 */
@Composable
fun weiloMochiToastColors(amColors: AmColors = AmTheme.colors): MochiToastColors =
    remember(amColors) { resolveWeiloMochiToastColors(amColors) }

/**
 * Application-wide Dynamic Island toast controller backed by [MochiToastState].
 *
 * Consecutive `show*` calls replace the active pill payload directly without closing and reopening,
 * allowing [MochiToastHost] to smoothly morph pill dimensions and blur-crossfade text in place.
 */
@Stable
class WeiloToastController internal constructor(
    internal val mochiState: MochiToastState?,
    val isNoOp: Boolean,
) {
    /** Most recent toast submitted to this controller while active, or `null` when dismissed/NoOp. */
    var activeToast: WeiloToastRecord? by mutableStateOf(null)
        private set

    /** Monotonic count of accepted `show*` calls (never increments on [NoOp]). */
    var showCount: Long by mutableLongStateOf(0L)
        private set

    /** Count of explicit [dismiss] calls (never incremented by consecutive `show*` replacements). */
    var dismissCount: Long by mutableLongStateOf(0L)
        private set

    /** Displays an informational Dynamic Island notice. */
    fun showInfo(
        title: String,
        subtitle: String? = null,
        durationMillis: Long = DEFAULT_INFO_DURATION_MS,
    ) {
        dispatch(
            kind = WeiloToastKind.Info,
            title = title,
            subtitle = subtitle,
            durationMillis = durationMillis,
            icon = InfoToastIcon,
            hasCustomIcon = false,
            onClick = null,
        )
    }

    /** Displays a success confirmation Dynamic Island notice. */
    fun showSuccess(
        title: String,
        subtitle: String? = null,
        durationMillis: Long = DEFAULT_SUCCESS_DURATION_MS,
    ) {
        dispatch(
            kind = WeiloToastKind.Success,
            title = title,
            subtitle = subtitle,
            durationMillis = durationMillis,
            icon = SuccessToastIcon,
            hasCustomIcon = false,
            onClick = null,
        )
    }

    /** Displays an error/warning Dynamic Island notice with slightly longer dwell time. */
    fun showError(
        title: String,
        subtitle: String? = null,
        durationMillis: Long = DEFAULT_ERROR_DURATION_MS,
    ) {
        dispatch(
            kind = WeiloToastKind.Error,
            title = title,
            subtitle = subtitle,
            durationMillis = durationMillis,
            icon = ErrorToastIcon,
            hasCustomIcon = false,
            onClick = null,
        )
    }

    /**
     * Displays a server/route switch notice with a stable Mochi server icon.
     *
     * Consecutive calls update the active [MochiToastState] directly with the same singleton icon
     * lambda so the Dynamic Island morphs smoothly in place without close-reopen or icon flicker.
     */
    fun showServerSwitch(
        serverName: String,
        routeLabel: String? = null,
    ) {
        dispatch(
            kind = WeiloToastKind.ServerSwitch,
            title = serverName,
            subtitle = routeLabel,
            durationMillis = DEFAULT_SERVER_SWITCH_DURATION_MS,
            icon = ServerToastIcon,
            hasCustomIcon = false,
            onClick = null,
        )
    }

    /** Displays a customizable Dynamic Island notice with an optional vector icon and tap action. */
    fun showCustom(
        title: String,
        subtitle: String? = null,
        icon: ImageVector? = null,
        durationMillis: Long = DEFAULT_INFO_DURATION_MS,
        onClick: (() -> Unit)? = null,
    ) {
        val iconSlot: (@Composable (Color) -> Unit)? = icon?.let { vector ->
            { tint ->
                Image(
                    imageVector = vector,
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(tint),
                    modifier = Modifier.size(TOAST_ICON_SIZE),
                )
            }
        }
        dispatch(
            kind = WeiloToastKind.Custom,
            title = title,
            subtitle = subtitle,
            durationMillis = durationMillis,
            icon = iconSlot,
            hasCustomIcon = icon != null,
            onClick = onClick,
        )
    }

    /** Dismisses the currently visible toast pill, if any. */
    fun dismiss() {
        if (isNoOp) return
        dismissCount += 1L
        activeToast = null
        mochiState?.dismiss()
    }

    private fun dispatch(
        kind: WeiloToastKind,
        title: String,
        subtitle: String?,
        durationMillis: Long,
        icon: (@Composable (Color) -> Unit)?,
        hasCustomIcon: Boolean,
        onClick: (() -> Unit)?,
    ) {
        if (isNoOp) return
        val normalizedTitle = title.trim()
        if (normalizedTitle.isEmpty()) return
        val normalizedSubtitle = subtitle?.trim()?.takeIf { it.isNotEmpty() }
        val safeDuration = durationMillis.coerceAtLeast(MIN_DURATION_MS)
        val nextSeq = showCount + 1L
        showCount = nextSeq
        activeToast = WeiloToastRecord(
            kind = kind,
            title = normalizedTitle,
            subtitle = normalizedSubtitle,
            durationMillis = safeDuration,
            sequence = nextSeq,
            hasCustomIcon = hasCustomIcon,
            hasOnClick = onClick != null,
        )
        mochiState?.show(
            title = normalizedTitle,
            subtitle = normalizedSubtitle,
            icon = icon,
            durationMillis = safeDuration,
            onClick = onClick,
        )
    }

    companion object {
        const val DEFAULT_INFO_DURATION_MS: Long = 2200L
        const val DEFAULT_SUCCESS_DURATION_MS: Long = 2200L
        const val DEFAULT_ERROR_DURATION_MS: Long = 2800L
        const val DEFAULT_SERVER_SWITCH_DURATION_MS: Long = 2200L
        private const val MIN_DURATION_MS: Long = 400L

        /** Safe no-op instance used as default in [LocalWeiloToastController] for previews and tests. */
        val NoOp: WeiloToastController = WeiloToastController(mochiState = null, isNoOp = true)

        /** Creates an in-memory controller without an Android Compose overlay host for JVM unit tests. */
        fun createForTest(): WeiloToastController = WeiloToastController(mochiState = null, isNoOp = false)
    }
}

/**
 * CompositionLocal supplying the global [WeiloToastController], defaulting to [WeiloToastController.NoOp]
 * so Compose previews and unit tests never throw when no root toast host is mounted.
 */
val LocalWeiloToastController: ProvidableCompositionLocal<WeiloToastController> =
    staticCompositionLocalOf { WeiloToastController.NoOp }

/**
 * Remembers a [WeiloToastController] backed by [rememberMochiToastState].
 */
@Composable
fun rememberWeiloToastController(): WeiloToastController {
    val mochiState = rememberMochiToastState()
    return remember(mochiState) {
        WeiloToastController(mochiState = mochiState, isNoOp = false)
    }
}

/**
 * Root Dynamic Island toast host wrapping [MochiToastHost].
 *
 * Mount once at the top of the app shell. [MochiToastHost] automatically positions the pill at
 * `statusBarsPadding() + 6.dp`, mounts in-window without blocking outside touches, and handles
 * press-hold pause, swipe-up dismissal, and in-place morphing across consecutive notices.
 */
@Composable
fun WeiloMochiToastHost(
    controller: WeiloToastController,
    modifier: Modifier = Modifier,
    colors: MochiToastColors = weiloMochiToastColors(),
) {
    val state = controller.mochiState ?: return
    MochiToastHost(
        state = state,
        modifier = modifier,
        colors = colors,
    )
}

private val TOAST_ICON_SIZE = 20.dp

// Singleton icon slots prevent MochiBlurCrossfade from redundantly crossfading identical icons
// during consecutive server switches or repeated semantic toasts.
private val InfoToastIcon: @Composable (Color) -> Unit = { tint ->
    WeiloMochiIcon(
        spec = WeiloMochiIcons.InfoCircle,
        selected = true,
        tint = tint,
        size = TOAST_ICON_SIZE,
    )
}

private val SuccessToastIcon: @Composable (Color) -> Unit = { _ ->
    WeiloMochiIcon(
        spec = WeiloMochiIcons.CheckmarkCircle,
        selected = true,
        tint = WeiloSwitchGreenDark,
        size = TOAST_ICON_SIZE,
    )
}

private val ErrorToastIcon: @Composable (Color) -> Unit = { _ ->
    WeiloMochiIcon(
        spec = WeiloMochiIcons.Warning,
        selected = true,
        tint = AmDarkColors.destructive,
        size = TOAST_ICON_SIZE,
    )
}

private val ServerToastIcon: @Composable (Color) -> Unit = { _ ->
    WeiloMochiIcon(
        spec = WeiloMochiIcons.Server,
        selected = true,
        tint = AmDarkColors.brandPrimary,
        size = TOAST_ICON_SIZE,
    )
}
