package com.amplayer.navidrome.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSelectFrame
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Available WeiloX launcher icon variants backed by Android `<activity-alias>` entries.
 */
enum class AppLauncherIcon(
    val aliasSuffix: String,
    val displayLabel: String,
    val subtitle: String,
    @param:androidx.annotation.StringRes val subtitleRes: Int,
    @param:DrawableRes val foregroundRes: Int,
    @param:ColorRes val backgroundColorRes: Int,
) {
    EIGHT_MAN_W2(
        aliasSuffix = ".Launcher8ManW2",
        displayLabel = "8MAN-W2",
        subtitle = "Default Icon",
        subtitleRes = R.string.settings_app_icon_default,
        foregroundRes = R.drawable.weilox_8man_w2_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_w2_icon_background,
    ),
    EIGHT_MAN_N(
        aliasSuffix = ".Launcher8ManN",
        displayLabel = "8MAN-N",
        subtitle = "Alternate Icon",
        subtitleRes = R.string.settings_app_icon_alternate,
        foregroundRes = R.drawable.weilox_8man_n_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_n_icon_background,
    ),
    EIGHT_MAN_W(
        aliasSuffix = ".Launcher8ManW",
        displayLabel = "8MAN-W",
        subtitle = "Alternate Icon",
        subtitleRes = R.string.settings_app_icon_alternate,
        foregroundRes = R.drawable.weilox_8man_w_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_w_icon_background,
    ),
    EIGHT_MAN(
        aliasSuffix = ".Launcher8Man",
        displayLabel = "8MAN",
        subtitle = "Alternate Icon",
        subtitleRes = R.string.settings_app_icon_alternate,
        foregroundRes = R.drawable.weilox_8man_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_icon_background,
    );

    companion object {
        val DEFAULT: AppLauncherIcon = EIGHT_MAN_W2

        fun fromNameOrDefault(name: String?): AppLauncherIcon {
            val normalized = name?.trim()?.uppercase() ?: return DEFAULT
            return when (normalized) {
                EIGHT_MAN_W2.name, "8MAN-W2", "8MAN_W2", "8MAN W2", "LAUNCHER8MANW2" -> EIGHT_MAN_W2
                EIGHT_MAN_N.name, "8MAN-N", "8MAN_N", "8MAN N", "LAUNCHER8MANN" -> EIGHT_MAN_N
                EIGHT_MAN_W.name, "8MAN-W", "8MAN_W", "8MAN W", "LAUNCHER8MANW" -> EIGHT_MAN_W
                EIGHT_MAN.name, "8MAN", "LAUNCHER8MAN" -> EIGHT_MAN
                else -> DEFAULT
            }
        }
    }
}

/**
 * Switches the enabled launcher `<activity-alias>` via [PackageManager] without killing the app.
 */
object LauncherIconSwitcher {

    internal const val ADAPTIVE_ICON_VIEWPORT_SCALE: Float = 108f / 72f

    internal fun isManifestDefaultEnabled(icon: AppLauncherIcon): Boolean =
        icon == AppLauncherIcon.DEFAULT

    internal fun isAliasEffectivelyEnabled(
        componentState: Int,
        manifestDefaultEnabled: Boolean,
    ): Boolean = when (componentState) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestDefaultEnabled
        else -> false
    }

    internal fun resolveCurrentIcon(
        states: Map<AppLauncherIcon, Int>,
    ): AppLauncherIcon {
        val effectivelyEnabled = AppLauncherIcon.entries.filter { icon ->
            val state = states[icon] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            isAliasEffectivelyEnabled(state, isManifestDefaultEnabled(icon))
        }
        return if (effectivelyEnabled.size == 1) {
            effectivelyEnabled.single()
        } else {
            resolveReconcileTarget(states) ?: AppLauncherIcon.DEFAULT
        }
    }

    internal fun resolveCurrentIcon(
        eightManW2State: Int,
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): AppLauncherIcon = resolveCurrentIcon(
        mapOf(
            AppLauncherIcon.EIGHT_MAN_W2 to eightManW2State,
            AppLauncherIcon.EIGHT_MAN_N to eightManNState,
            AppLauncherIcon.EIGHT_MAN_W to eightManWState,
            AppLauncherIcon.EIGHT_MAN to eightManState,
        ),
    )

    /**
     * Returns the single icon that should be applied when launcher aliases are inconsistent
     * (0 enabled or >=2 enabled, e.g. after upgrading when a non-default alias retained an
     * explicit ENABLED override alongside the new manifest-default alias), or `null` when
     * exactly one alias is already effectively enabled.
     *
     * When exactly one alias has an explicit [PackageManager.COMPONENT_ENABLED_STATE_ENABLED]
     * override, that explicit user selection is preserved and all other aliases are disabled.
     * Otherwise (0 enabled or multiple explicit ENABLED overrides), reconciliation falls back
     * to [AppLauncherIcon.DEFAULT].
     */
    internal fun resolveReconcileTarget(
        states: Map<AppLauncherIcon, Int>,
    ): AppLauncherIcon? {
        val effectivelyEnabled = AppLauncherIcon.entries.filter { icon ->
            val state = states[icon] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            isAliasEffectivelyEnabled(state, isManifestDefaultEnabled(icon))
        }
        if (effectivelyEnabled.size == 1) {
            return null
        }
        val explicitlyEnabled = AppLauncherIcon.entries.filter { icon ->
            states[icon] == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        return if (explicitlyEnabled.size == 1) {
            explicitlyEnabled.single()
        } else {
            AppLauncherIcon.DEFAULT
        }
    }

    internal fun resolveReconcileTarget(
        eightManW2State: Int,
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): AppLauncherIcon? = resolveReconcileTarget(
        mapOf(
            AppLauncherIcon.EIGHT_MAN_W2 to eightManW2State,
            AppLauncherIcon.EIGHT_MAN_N to eightManNState,
            AppLauncherIcon.EIGHT_MAN_W to eightManWState,
            AppLauncherIcon.EIGHT_MAN to eightManState,
        ),
    )

    internal fun needsAliasReconcile(
        states: Map<AppLauncherIcon, Int>,
    ): Boolean = resolveReconcileTarget(states) != null

    internal fun needsAliasReconcile(
        eightManW2State: Int,
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): Boolean = resolveReconcileTarget(
        eightManW2State = eightManW2State,
        eightManNState = eightManNState,
        eightManWState = eightManWState,
        eightManState = eightManState,
    ) != null

    fun currentIcon(context: Context): AppLauncherIcon {
        val states = readAllComponentStates(context)
        return resolveCurrentIcon(states)
    }

    /**
     * Ensures exactly one launcher `<activity-alias>` is active. Leaves normal single-alias
     * states untouched so standard app launches never invoke [PackageManager].
     */
    @Synchronized
    fun reconcileAliasesIfNeeded(context: Context): Boolean {
        val states = readAllComponentStates(context)
        val target = resolveReconcileTarget(states) ?: return false
        return applyIcon(context, target)
    }

    @Synchronized
    fun applyIcon(context: Context, target: AppLauncherIcon): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        val enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flags = PackageManager.DONT_KILL_APP

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val changes = AppLauncherIcon.entries.map { icon ->
                    PackageManager.ComponentEnabledSetting(
                        ComponentName(pkg, pkg + icon.aliasSuffix),
                        if (icon == target) enabled else disabled,
                        flags,
                    )
                }
                pm.setComponentEnabledSettings(changes)
            } else {
                val enableTarget = ComponentName(pkg, pkg + target.aliasSuffix)
                pm.setComponentEnabledSetting(enableTarget, enabled, flags)
                AppLauncherIcon.entries.forEach { icon ->
                    if (icon != target) {
                        pm.setComponentEnabledSetting(
                            ComponentName(pkg, pkg + icon.aliasSuffix),
                            disabled,
                            flags,
                        )
                    }
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun readAllComponentStates(context: Context): Map<AppLauncherIcon, Int> {
        val pm = context.packageManager
        val pkg = context.packageName
        return AppLauncherIcon.entries.associateWith { icon ->
            readComponentState(pm, pkg, icon)
        }
    }

    private fun readComponentState(
        pm: PackageManager,
        pkg: String,
        icon: AppLauncherIcon,
    ): Int {
        val component = ComponentName(pkg, pkg + icon.aliasSuffix)
        return runCatching { pm.getComponentEnabledSetting(component) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }
}

private val ADAPTIVE_ICON_PREVIEW_TILE_SIZE = 56.dp
private val ADAPTIVE_ICON_FOREGROUND_LAYER_SIZE =
    ADAPTIVE_ICON_PREVIEW_TILE_SIZE * LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE

@Composable
internal fun AppLauncherIconSelector(
    selectedIcon: AppLauncherIcon,
    onSelectIcon: (AppLauncherIcon) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val iconBorderShape = remember { MochiRoundedRectangle(13.dp) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = androidx.compose.ui.res.stringResource(R.string.settings_app_icon_title),
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelPrimary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppLauncherIcon.entries.chunked(2).forEach { rowIcons ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    rowIcons.forEach { option ->
                        val isSelected = option == selectedIcon
                        WeiloMochiSelectFrame(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) {
                                    onSelectIcon(option)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            label = option.displayLabel,
                            subtitle = androidx.compose.ui.res.stringResource(option.subtitleRes),
                            showCheck = true,
                            cornerRadius = 18.dp,
                            frameModifier = Modifier
                                .size(ADAPTIVE_ICON_PREVIEW_TILE_SIZE + 12.dp)
                                .testTag("settings_app_icon_${option.name.lowercase()}"),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(colorResource(id = option.backgroundColorRes))
                                    .border(
                                        width = 0.5.dp,
                                        color = Color.Black.copy(alpha = 0.12f),
                                        shape = iconBorderShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = painterResource(id = option.foregroundRes),
                                    contentDescription = option.displayLabel,
                                    modifier = Modifier.requiredSize(ADAPTIVE_ICON_FOREGROUND_LAYER_SIZE),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
