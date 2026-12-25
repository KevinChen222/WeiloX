package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogColors
import ui.feice.mochi.basic.MochiDialogDefaults
import ui.feice.mochi.basic.MochiDialogScrollContent
import ui.feice.mochi.basic.MochiDialogScrollContentDefaults
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import com.amplayer.navidrome.core.designsystem.automation.RegisterAutomationOverlayHook
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiSheetState
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.navigation.MochiNavigator

private val WeiloOledDialogButtonColor: Color = Color(0xFF232329)

// Tracks actions created with dismissOnClick = false without leaking references or altering Mochi's API.
private val NonDismissingDialogActions: MutableSet<MochiDialogAction> =
    Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

/**
 * Ref-counted demand tracker allowing modal/subpage `liquidGlassSource` modifiers to remain active
 * from Frame 0 through exit animations of any hosted [WeiloMochiDialog],
 * [WeiloMochiConfirmationDialog], or [WeiloMochiSheet], preventing sampled backdrops from returning
 * empty/transparent frames during presentation or dismissal.
 */
@Stable
class ModalBackdropDemandTracker {
    private var activeCount by mutableIntStateOf(0)

    val isActive: Boolean
        get() = activeCount > 0

    fun acquire() {
        activeCount++
    }

    fun release() {
        if (activeCount > 0) {
            activeCount--
        }
    }
}

val LocalModalBackdropDemandTracker: ProvidableCompositionLocal<ModalBackdropDemandTracker?> =
    staticCompositionLocalOf { null }

@Composable
fun rememberModalBackdropDemandTracker(): ModalBackdropDemandTracker =
    remember { ModalBackdropDemandTracker() }

@Composable
fun AcquireModalBackdropDemand(
    active: Boolean,
    tracker: ModalBackdropDemandTracker? = LocalModalBackdropDemandTracker.current,
) {
    DisposableEffect(tracker, active) {
        if (tracker != null && active) {
            tracker.acquire()
            onDispose { tracker.release() }
        } else {
            onDispose {}
        }
    }
}

@Composable
private fun rememberDialogBackdropDemandActive(visible: Boolean): Boolean {
    val reduceMotion = mochiReduceMotion()
    var hasOpened by remember { mutableStateOf(visible) }
    var holdExit by remember { mutableStateOf(false) }
    if (visible) {
        hasOpened = true
        holdExit = true
    }
    LaunchedEffect(visible, reduceMotion) {
        if (visible) {
            holdExit = true
        } else if (hasOpened) {
            try {
                if (!reduceMotion) {
                    Animatable(1f).animateTo(0f, MochiMotionTokens.Settle)
                }
                delay(32L)
            } finally {
                holdExit = false
            }
        }
    }
    return visible || holdExit
}

/**
 * Pure helper resolving [MochiDialogColors] with WeiloX brand red primary (`#FA233B` Light /
 * `#FB5C74` Dark & OLED), destructive red (`#D70015` Light / `#FF4245` Dark & OLED), and elevated
 * `OLED_BLACK` card contrast (`#16161A` surface with `#232329` neutral action capsules).
 */
fun resolveWeiloMochiDialogColors(
    base: MochiDialogColors,
    amColors: AmColors,
): MochiDialogColors = base.copy(
    container = when {
        amColors.isOled -> WeiloOledCardElevatedColor
        amColors.isDark -> AmDarkColors.surfaceElevated
        else -> AmLightColors.surfaceCard
    },
    title = amColors.labelPrimary,
    message = amColors.labelSecondary,
    button = when {
        amColors.isOled -> WeiloOledDialogButtonColor
        else -> base.button
    },
    buttonContent = amColors.labelPrimary,
    primary = amColors.brandPrimary,
    onPrimary = amColors.onBrandPrimary,
    destructive = amColors.destructive,
)

/**
 * Remembers WeiloX-branded [MochiDialogColors] for [WeiloMochiDialog] and [WeiloMochiConfirmationDialog].
 */
@Composable
fun weiloMochiDialogColors(amColors: AmColors = AmTheme.colors): MochiDialogColors {
    val base = MochiDialogDefaults.colors()
    return remember(base, amColors) {
        resolveWeiloMochiDialogColors(base = base, amColors = amColors)
    }
}

/**
 * Resolves the background surface color for [WeiloMochiSheet]:
 * - Light: `#F2F2F7` grouped canvas so white `#FFFFFF` list cards stand out.
 * - Dark: `#1C1C1E` elevated dark sheet so `#2C2C2E` cards stand out.
 * - OLED Black: `#16161A` elevated OLED sheet subtly lifted above `#000000` canvas and `#0C0C0E` cards.
 */
fun resolveWeiloMochiSheetBackgroundColor(amColors: AmColors): Color = when {
    amColors.isOled -> WeiloOledCardElevatedColor
    amColors.isDark -> AmDarkColors.surfaceCard
    else -> AmLightColors.bgGroupedPrimary
}

/**
 * Remembers the theme-aligned background surface color for [WeiloMochiSheet].
 */
@Composable
fun weiloMochiSheetBackgroundColor(amColors: AmColors = AmTheme.colors): Color =
    remember(amColors) { resolveWeiloMochiSheetBackgroundColor(amColors) }

/**
 * Convenience builder for [MochiDialogAction].
 *
 * When [dismissOnClick] is `false`, [WeiloMochiDialog] and [WeiloMochiConfirmationDialog] invoke
 * [onClick] without automatically firing `onDismissRequest`, allowing form dialogs to validate
 * input and remain open on error.
 */
fun weiloDialogAction(
    label: String,
    role: MochiDialogActionRole = MochiDialogActionRole.Default,
    holdToConfirm: Boolean = false,
    enabled: Boolean = true,
    dismissOnClick: Boolean = true,
    onClick: () -> Unit = {},
): MochiDialogAction = MochiDialogAction(
    label = label,
    role = role,
    enabled = enabled,
    holdToConfirm = holdToConfirm,
    onClick = onClick,
).also { action ->
    if (!dismissOnClick) {
        NonDismissingDialogActions.add(action)
    }
}

/**
 * Returns whether [action] dismisses its hosting [WeiloMochiDialog] automatically when activated.
 */
fun isWeiloDialogActionDismissOnClick(action: MochiDialogAction): Boolean =
    !NonDismissingDialogActions.contains(action)

/**
 * WeiloX-branded iOS 26 alert dialog wrapping [MochiDialog].
 *
 * Features `38.dp` G2 concentric corners (`ButtonHeight(48dp)/2 + ButtonInset(14dp)`), automatic
 * 2-button horizontal / 3+-button vertical capsule layout, finger-slide action selection, optional
 * [MochiDialogAction.holdToConfirm], `PredictiveBackHandler`, `imePadding`, and brand-red /
 * destructive / OLED `#16161A` contrast calibration.
 */
@Composable
fun WeiloMochiDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    actions: List<MochiDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: (@Composable () -> Unit)? = null,
    dismissOnOutsideTap: Boolean = true,
    dismissOnBack: Boolean = true,
    colors: MochiDialogColors = weiloMochiDialogColors(),
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    if (visible) {
        RegisterAutomationOverlayHook("mochi_dialog", "*", listOf("settings.licenses.dialog", "mochi_dialog")) {
            if (dismissOnBack) currentOnDismiss()
        }
    }
    val backdropTracker = LocalModalBackdropDemandTracker.current
    AcquireModalBackdropDemand(
        active = rememberDialogBackdropDemandActive(visible),
        tracker = backdropTracker,
    )
    var suppressNextDismiss by remember { mutableStateOf(false) }
    val immutableActions: ImmutableList<MochiDialogAction> = remember(actions) {
        actions.map { action ->
            if (isWeiloDialogActionDismissOnClick(action)) {
                action
            } else {
                MochiDialogAction(
                    label = action.label,
                    role = action.role,
                    enabled = action.enabled,
                    holdToConfirm = action.holdToConfirm,
                    onClick = {
                        suppressNextDismiss = true
                        try {
                            action.onClick()
                        } catch (t: Throwable) {
                            suppressNextDismiss = false
                            throw t
                        }
                    },
                )
            }
        }.toImmutableList()
    }
    val trackedIcon: (@Composable () -> Unit)? = icon?.let { iconContent ->
        {
            AcquireModalBackdropDemand(active = true, tracker = backdropTracker)
            iconContent()
        }
    }
    val trackedContent: (@Composable ColumnScope.() -> Unit)? = content?.let { bodyContent ->
        {
            AcquireModalBackdropDemand(active = true, tracker = backdropTracker)
            bodyContent()
        }
    }

    MochiDialog(
        visible = visible,
        onDismissRequest = {
            if (suppressNextDismiss) {
                suppressNextDismiss = false
            } else {
                currentOnDismiss()
            }
        },
        title = title,
        actions = immutableActions,
        modifier = modifier,
        message = message,
        icon = trackedIcon,
        dismissOnOutsideTap = dismissOnOutsideTap,
        dismissOnBack = dismissOnBack,
        colors = colors,
        content = trackedContent,
    )
}

/**
 * WeiloX-branded iOS 26 confirmation dialog wrapping [MochiConfirmationDialog] (centered capsule
 * actions with outside-tap dismissal and support for [MochiDialogAction.holdToConfirm]).
 */
@Composable
fun WeiloMochiConfirmationDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    actions: List<MochiDialogAction>,
    modifier: Modifier = Modifier,
    title: String? = null,
    message: String? = null,
    colors: MochiDialogColors = weiloMochiDialogColors(),
) {
    val hasNonDismissing = remember(actions) {
        actions.any { !isWeiloDialogActionDismissOnClick(it) }
    }
    if (hasNonDismissing) {
        WeiloMochiDialog(
            visible = visible,
            onDismissRequest = onDismissRequest,
            title = title ?: message.orEmpty(),
            actions = actions,
            modifier = modifier,
            message = if (title != null) message else null,
            dismissOnOutsideTap = true,
            dismissOnBack = true,
            colors = colors,
        )
        return
    }
    val immutableActions = remember(actions) { actions.toImmutableList() }
    if (visible) {
        RegisterAutomationOverlayHook("mochi_dialog", "*", listOf("mochi_dialog"), onDismissRequest)
    }
    AcquireModalBackdropDemand(active = rememberDialogBackdropDemandActive(visible))
    MochiConfirmationDialog(
        visible = visible,
        onDismissRequest = onDismissRequest,
        actions = immutableActions,
        modifier = modifier,
        title = title,
        message = message,
        colors = colors,
    )
}

/**
 * Scrollable dialog body with edge fade masks wrapping [MochiDialogScrollContent].
 */
@Composable
fun WeiloMochiDialogScrollContent(
    modifier: Modifier = Modifier,
    maxHeight: Dp = MochiDialogScrollContentDefaults.MaxHeight,
    content: @Composable ColumnScope.() -> Unit,
) {
    MochiDialogScrollContent(
        modifier = modifier,
        maxHeight = maxHeight,
        content = content,
    )
}

/**
 * Declarative `visible`-driven in-window bottom sheet wrapping [MochiSheet].
 *
 * Runs inside the same Activity window (no secondary dialog window), preserving shared backdrops,
 * multi-detent drag physics (`Medium` / `Large`), predictive back shrinking, IME lifting/padding,
 * and Light / Dark / OLED surface contrast.
 */
@Composable
fun WeiloMochiSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    detents: List<MochiSheetDetent> = listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large),
    initialDetent: MochiSheetDetent = detents.firstOrNull() ?: MochiSheetDetent.Medium,
    title: String? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    grabber: Boolean = true,
    hideNavigationBar: Boolean = false,
    color: Color = weiloMochiSheetBackgroundColor(),
    navigator: MochiNavigator? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val resolvedDetents = remember(detents) {
        detents.ifEmpty { listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large) }
    }
    val resolvedInitial = if (initialDetent in resolvedDetents) initialDetent else resolvedDetents.first()
    val sheetState = rememberMochiSheetState(
        detents = resolvedDetents,
        initial = resolvedInitial,
    )
    val currentVisible by rememberUpdatedState(visible)
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    LaunchedEffect(visible, sheetState) {
        if (visible) {
            if (!sheetState.isVisible) {
                sheetState.show()
            }
        } else {
            if (sheetState.isVisible) {
                sheetState.hide()
            }
        }
    }
    LaunchedEffect(sheetState) {
        var wasShown = sheetState.isVisible
        snapshotFlow { sheetState.isVisible }.collect { isNowVisible ->
            if (wasShown && !isNowVisible && currentVisible) {
                currentOnDismiss()
            }
            wasShown = isNowVisible
        }
    }
    AcquireModalBackdropDemand(active = visible)
    WeiloMochiSheet(
        state = sheetState,
        onDismissRequest = { if (currentVisible) currentOnDismiss() },
        modifier = modifier,
        title = title,
        navigationIcon = navigationIcon,
        actions = actions,
        grabber = grabber,
        hideNavigationBar = hideNavigationBar,
        color = color,
        navigator = navigator,
        content = content,
    )
}

/**
 * State-driven in-window bottom sheet wrapping [MochiSheet] for callers that also attach
 * `Modifier.mochiSheetBackdrop(state)` or control [MochiSheetState] imperatively.
 */
@Composable
fun WeiloMochiSheet(
    state: MochiSheetState,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    grabber: Boolean = true,
    hideNavigationBar: Boolean = false,
    color: Color = weiloMochiSheetBackgroundColor(),
    navigator: MochiNavigator? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdropTracker = LocalModalBackdropDemandTracker.current
    AcquireModalBackdropDemand(active = state.isVisible, tracker = backdropTracker)
    MochiSheet(
        state = state,
        modifier = modifier,
        onDismiss = onDismissRequest,
        color = color,
        grabber = grabber,
        hideNavigationBar = hideNavigationBar,
        navigator = navigator,
    ) {
        AcquireModalBackdropDemand(active = true, tracker = backdropTracker)
        if (title != null || navigationIcon != null || actions != null) {
            MochiSheetHeader(
                title = title.orEmpty(),
                navigationIcon = navigationIcon,
                actions = actions,
            )
        }
        content()
    }
}

/**
 * Concentrically inset scrollable body container for [WeiloMochiSheet], wrapping [MochiSheetContent].
 */
@Composable
fun WeiloMochiSheetContent(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    MochiSheetContent(
        modifier = modifier,
        verticalArrangement = verticalArrangement,
        content = content,
    )
}
