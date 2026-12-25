package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloTipBannerColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

/**
 * Narrow UI bridge decoupling Onboarding, Home, Library, and Server Management from the concrete
 * legacy Subsonic cleanup/migration coordinator.
 */
interface LegacyMigrationUiBridge {
    val pendingLegacyCount: StateFlow<Int>
    val isNavidromePluginInstalled: StateFlow<Boolean>
    suspend fun migrateAll(): Result<Int>
    suspend fun clearLegacyServers(): Result<Int> = Result.success(0)
}

object NoOpLegacyMigrationUiBridge : LegacyMigrationUiBridge {
    override val pendingLegacyCount: StateFlow<Int> = MutableStateFlow(0)
    override val isNavidromePluginInstalled: StateFlow<Boolean> = MutableStateFlow(false)
    override suspend fun migrateAll(): Result<Int> = Result.success(0)
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class LegacyMigrationUiBridgeModule {
    @BindsOptionalOf
    abstract fun bindOptionalLegacyMigrationUiBridge(): LegacyMigrationUiBridge
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface LegacyMigrationUiBridgeEntryPoint {
    fun optionalLegacyMigrationUiBridge(): Optional<LegacyMigrationUiBridge>
}

@Composable
internal fun rememberLegacyMigrationUiBridge(): LegacyMigrationUiBridge {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                LegacyMigrationUiBridgeEntryPoint::class.java,
            ).optionalLegacyMigrationUiBridge().orElse(NoOpLegacyMigrationUiBridge)
        }.getOrDefault(NoOpLegacyMigrationUiBridge)
    }
}

internal fun shouldShowLegacyUpgradeNotice(
    activeServerIsLegacySubsonic: Boolean,
    pendingLegacyCount: Int,
): Boolean = activeServerIsLegacySubsonic || pendingLegacyCount > 0

/**
 * Clean, full-width stacked Architecture Upgrade Notice shown on Home, Library, Source Management,
 * and Onboarding whenever legacy native-Subsonic server entries exist.
 */
@Composable
internal fun LegacyArchitectureUpgradeNoticeCard(
    bridge: LegacyMigrationUiBridge,
    onExportBackup: () -> Unit,
    modifier: Modifier = Modifier,
    activeServerIsLegacy: Boolean = false,
) {
    val pendingCount by bridge.pendingLegacyCount.collectAsStateWithLifecycle()
    if (!shouldShowLegacyUpgradeNotice(activeServerIsLegacy, pendingCount)) return

    val colors = AmTheme.colors
    val bannerColors = weiloTipBannerColors(tone = WeiloTipBannerTone.Warning)
    val cardShape = remember { MochiRoundedRectangle(22.dp) }
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val scope = rememberCoroutineScope()
    var isClearing by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val bodyText = if (pendingCount > 0) {
        stringResource(R.string.server_legacy_upgrade_body, pendingCount)
    } else {
        stringResource(R.string.server_legacy_upgrade_body_generic)
    }

    val requestClear: () -> Unit = {
        if (!isClearing) showClearConfirm = true
    }

    val baseModifier = if (showClearConfirm) {
        modifier.fillMaxWidth().clearAndSetSemantics {}
    } else {
        modifier
            .fillMaxWidth()
            .testTag("legacy_upgrade_banner")
            .automationTarget("servers.legacy_upgrade.banner", AutomationTargetType.SECTION)
    }

    Column(
        modifier = baseModifier
            .background(bannerColors.container, cardShape)
            .border(width = 0.75.dp, color = bannerColors.border, shape = cardShape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isClearing) {
                    WeiloMochiActivityIndicator(size = 18.dp, color = bannerColors.icon)
                } else {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Warning,
                        selected = true,
                        tint = bannerColors.icon,
                        size = 20.dp,
                    )
                }
                Text(
                    text = stringResource(R.string.server_legacy_upgrade_title),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    color = bannerColors.title,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = bodyText,
                style = MochiTheme.textStyles.subhead,
                color = bannerColors.message,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WeiloMochiButton(
                onClick = onExportBackup,
                enabled = !isClearing,
                style = MochiButtonStyle.Filled,
                minHeight = 42.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                yieldToScroll = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("legacy_upgrade_backup_btn")
                    .automationTarget(
                        id = "servers.legacy_upgrade.backup",
                        type = AutomationTargetType.BUTTON,
                        enabled = !isClearing,
                        onClick = onExportBackup,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.server_legacy_upgrade_backup_action),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onBrandPrimary,
                    maxLines = 1,
                )
            }
            WeiloMochiButton(
                onClick = requestClear,
                enabled = !isClearing,
                style = MochiButtonStyle.Tonal,
                destructive = true,
                minHeight = 42.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                yieldToScroll = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("legacy_upgrade_clear_btn")
                    .automationTarget(
                        id = "servers.legacy_upgrade.clear",
                        type = AutomationTargetType.BUTTON,
                        enabled = !isClearing,
                        onClick = requestClear,
                    ),
            ) {
                Text(
                    text = stringResource(
                        if (isClearing) {
                            R.string.server_legacy_upgrade_clearing
                        } else {
                            R.string.server_legacy_upgrade_clear_action
                        },
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (!isClearing) colors.destructive else colors.labelTertiary,
                    maxLines = 1,
                )
            }
        }
    }

    if (showClearConfirm) {
        RegisterAutomationOverlay(
            overlayId = "servers.legacy_upgrade.clear_confirm",
            occludedTargetPrefix = "servers.legacy_upgrade",
            onBack = { if (!isClearing) showClearConfirm = false },
        )
    }
    WeiloMochiConfirmationDialog(
        visible = showClearConfirm,
        onDismissRequest = { if (!isClearing) showClearConfirm = false },
        title = stringResource(R.string.server_legacy_upgrade_clear_confirm_title),
        message = stringResource(R.string.server_legacy_upgrade_clear_confirm_body),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isClearing,
                onClick = { showClearConfirm = false },
            ),
            weiloDialogAction(
                label = stringResource(R.string.server_legacy_upgrade_clear_action),
                role = MochiDialogActionRole.Destructive,
                enabled = !isClearing,
                onClick = {
                    if (isClearing) return@weiloDialogAction
                    showClearConfirm = false
                    isClearing = true
                    scope.launch {
                        try {
                            val result = runSuspendCatching { bridge.clearLegacyServers().getOrThrow() }
                            result.onSuccess { cleared ->
                                toastController.showSuccess(
                                    context.getString(R.string.server_legacy_upgrade_clear_success, cleared),
                                )
                            }.onFailure { err ->
                                val detail = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                                toastController.showError(
                                    context.getString(R.string.server_legacy_upgrade_clear_failed, detail),
                                )
                            }
                        } finally {
                            isClearing = false
                        }
                    }
                },
            ),
        ),
    )
}

@Composable
internal fun LegacyMigrationBannerCard(
    bridge: LegacyMigrationUiBridge,
    onInstallNavidromePlugin: () -> Unit,
    modifier: Modifier = Modifier,
    activeServerIsLegacy: Boolean = false,
) {
    LegacyArchitectureUpgradeNoticeCard(
        bridge = bridge,
        onExportBackup = onInstallNavidromePlugin,
        modifier = modifier,
        activeServerIsLegacy = activeServerIsLegacy,
    )
}
