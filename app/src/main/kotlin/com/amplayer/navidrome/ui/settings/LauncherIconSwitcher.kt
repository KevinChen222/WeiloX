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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Available WeiloX launcher icon variants backed by Android `<activity-alias>` entries.
 */
enum class AppLauncherIcon(
    val aliasSuffix: String,
    val displayLabel: String,
    val subtitle: String,
    @param:DrawableRes val foregroundRes: Int,
    @param:ColorRes val backgroundColorRes: Int,
) {
    EIGHT_MAN_N(
        aliasSuffix = ".Launcher8ManN",
        displayLabel = "8MAN-N",
        subtitle = "默认图标",
        foregroundRes = R.drawable.weilox_8man_n_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_n_icon_background,
    ),
    EIGHT_MAN_W(
        aliasSuffix = ".Launcher8ManW",
        displayLabel = "8MAN-W",
        subtitle = "备用图标",
        foregroundRes = R.drawable.weilox_8man_w_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_w_icon_background,
    ),
    EIGHT_MAN(
        aliasSuffix = ".Launcher8Man",
        displayLabel = "8MAN",
        subtitle = "备用图标",
        foregroundRes = R.drawable.weilox_8man_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_icon_background,
    );

    companion object {
        val DEFAULT: AppLauncherIcon = EIGHT_MAN_N

        fun fromNameOrDefault(name: String?): AppLauncherIcon {
            val normalized = name?.trim()?.uppercase() ?: return DEFAULT
            return when (normalized) {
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
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): AppLauncherIcon = resolveCurrentIcon(
        mapOf(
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
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): AppLauncherIcon? = resolveReconcileTarget(
        mapOf(
            AppLauncherIcon.EIGHT_MAN_N to eightManNState,
            AppLauncherIcon.EIGHT_MAN_W to eightManWState,
            AppLauncherIcon.EIGHT_MAN to eightManState,
        ),
    )

    internal fun needsAliasReconcile(
        states: Map<AppLauncherIcon, Int>,
    ): Boolean = resolveReconcileTarget(states) != null

    internal fun needsAliasReconcile(
        eightManNState: Int,
        eightManWState: Int,
        eightManState: Int,
    ): Boolean = resolveReconcileTarget(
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
    val tileShape = ContinuousRoundedRectangle(16.dp)
    val iconShape = ContinuousRoundedRectangle(13.dp)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "应用图标",
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelPrimary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppLauncherIcon.entries.forEach { option ->
                val isSelected = option == selectedIcon
                val borderColor = if (isSelected) {
                    colors.brandPrimary
                } else {
                    colors.separatorHairline
                }
                Box(
                    modifier = Modifier
                        .testTag("settings_app_icon_${option.name.lowercase()}")
                        .clip(tileShape)
                        .background(
                            color = if (isSelected) {
                                colors.brandPrimary.copy(alpha = 0.10f)
                            } else {
                                colors.surfaceElevated
                            },
                            shape = tileShape,
                        )
                        .border(
                            width = if (isSelected) 2.dp else 0.5.dp,
                            color = borderColor,
                            shape = tileShape,
                        )
                        .clickable {
                            if (!isSelected) {
                                onSelectIcon(option)
                            }
                        }
                        .padding(6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(ADAPTIVE_ICON_PREVIEW_TILE_SIZE)
                            .clip(iconShape)
                            .background(colorResource(id = option.backgroundColorRes), iconShape)
                            .border(
                                width = 0.5.dp,
                                color = Color.Black.copy(alpha = 0.12f),
                                shape = iconShape,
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
