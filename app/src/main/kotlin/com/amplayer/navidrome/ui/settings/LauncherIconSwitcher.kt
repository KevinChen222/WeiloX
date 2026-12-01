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
    EIGHT_MAN(
        aliasSuffix = ".Launcher8Man",
        displayLabel = "8MAN",
        subtitle = "默认图标",
        foregroundRes = R.drawable.weilox_8man_icon_foreground,
        backgroundColorRes = R.color.weilox_8man_icon_background,
    ),
    RED(
        aliasSuffix = ".LauncherRed",
        displayLabel = "经典红",
        subtitle = "备用图标",
        foregroundRes = R.drawable.weilox_icon_foreground,
        backgroundColorRes = R.color.weilox_icon_background,
    );

    companion object {
        val DEFAULT: AppLauncherIcon = EIGHT_MAN

        fun fromNameOrDefault(name: String?): AppLauncherIcon {
            val normalized = name?.trim()?.uppercase() ?: return DEFAULT
            return when (normalized) {
                EIGHT_MAN.name, "8MAN", "LAUNCHER8MAN", "PIXEL_04B" -> EIGHT_MAN
                RED.name, "LAUNCHERRED" -> RED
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

    internal fun isAliasEffectivelyEnabled(
        componentState: Int,
        manifestDefaultEnabled: Boolean,
    ): Boolean = when (componentState) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestDefaultEnabled
        else -> false
    }

    internal fun resolveCurrentIcon(
        eightManState: Int,
        redState: Int,
    ): AppLauncherIcon {
        val eightManEnabled = isAliasEffectivelyEnabled(eightManState, manifestDefaultEnabled = true)
        val redEnabled = isAliasEffectivelyEnabled(redState, manifestDefaultEnabled = false)
        return if (redEnabled && !eightManEnabled) {
            AppLauncherIcon.RED
        } else {
            AppLauncherIcon.DEFAULT
        }
    }

    /**
     * Returns true when both launcher aliases are simultaneously enabled (for example after
     * upgrading from a build where `.LauncherRed` had an explicit ENABLED override) or when
     * neither alias is enabled.
     */
    internal fun needsAliasReconcile(
        eightManState: Int,
        redState: Int,
    ): Boolean {
        val eightManEnabled = isAliasEffectivelyEnabled(eightManState, manifestDefaultEnabled = true)
        val redEnabled = isAliasEffectivelyEnabled(redState, manifestDefaultEnabled = false)
        return eightManEnabled == redEnabled
    }

    fun currentIcon(context: Context): AppLauncherIcon {
        val pm = context.packageManager
        val pkg = context.packageName
        val eightManState = readComponentState(pm, pkg, AppLauncherIcon.EIGHT_MAN)
        val redState = readComponentState(pm, pkg, AppLauncherIcon.RED)
        return resolveCurrentIcon(eightManState = eightManState, redState = redState)
    }

    /**
     * Ensures exactly one launcher `<activity-alias>` is active. Leaves normal single-alias
     * states untouched so standard app launches never invoke [PackageManager].
     */
    @Synchronized
    fun reconcileAliasesIfNeeded(context: Context): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        val eightManState = readComponentState(pm, pkg, AppLauncherIcon.EIGHT_MAN)
        val redState = readComponentState(pm, pkg, AppLauncherIcon.RED)
        if (!needsAliasReconcile(eightManState = eightManState, redState = redState)) {
            return false
        }
        return applyIcon(context, AppLauncherIcon.DEFAULT)
    }

    @Synchronized
    fun applyIcon(context: Context, target: AppLauncherIcon): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        val eightManComponent = ComponentName(pkg, pkg + AppLauncherIcon.EIGHT_MAN.aliasSuffix)
        val redComponent = ComponentName(pkg, pkg + AppLauncherIcon.RED.aliasSuffix)
        val enableTarget = if (target == AppLauncherIcon.RED) redComponent else eightManComponent
        val disableOther = if (target == AppLauncherIcon.RED) eightManComponent else redComponent
        val enabled = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabled = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val flags = PackageManager.DONT_KILL_APP

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.setComponentEnabledSettings(
                    listOf(
                        PackageManager.ComponentEnabledSetting(enableTarget, enabled, flags),
                        PackageManager.ComponentEnabledSetting(disableOther, disabled, flags),
                    ),
                )
            } else {
                pm.setComponentEnabledSetting(enableTarget, enabled, flags)
                pm.setComponentEnabledSetting(disableOther, disabled, flags)
            }
            true
        }.getOrDefault(false)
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

private val ADAPTIVE_ICON_PREVIEW_TILE_SIZE = 44.dp
private val ADAPTIVE_ICON_FOREGROUND_LAYER_SIZE =
    ADAPTIVE_ICON_PREVIEW_TILE_SIZE * LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE

@Composable
internal fun AppLauncherIconSelector(
    selectedIcon: AppLauncherIcon,
    onSelectIcon: (AppLauncherIcon) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val tileShape = ContinuousRoundedRectangle(14.dp)
    val iconShape = ContinuousRoundedRectangle(12.dp)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "应用图标",
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelPrimary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppLauncherIcon.entries.forEach { option ->
                val isSelected = option == selectedIcon
                val borderColor = if (isSelected) {
                    colors.brandPrimary
                } else {
                    colors.separatorHairline
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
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
                            width = if (isSelected) 1.5.dp else 0.5.dp,
                            color = borderColor,
                            shape = tileShape,
                        )
                        .clickable {
                            if (!isSelected) {
                                onSelectIcon(option)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = option.displayLabel,
                            style = AmTheme.typography.subhead.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = colors.labelPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = if (isSelected) "当前使用" else option.subtitle,
                            style = AmTheme.typography.caption1,
                            color = if (isSelected) colors.brandPrimary else colors.labelSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
