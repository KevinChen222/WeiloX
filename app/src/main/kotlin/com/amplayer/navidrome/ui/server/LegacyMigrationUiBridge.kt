package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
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

/**
 * Narrow UI bridge decoupling Onboarding and Server Management from the concrete legacy
 * Navidrome/Subsonic migration coordinator.
 */
interface LegacyMigrationUiBridge {
    val pendingLegacyCount: StateFlow<Int>
    val isNavidromePluginInstalled: StateFlow<Boolean>
    suspend fun migrateAll(): Result<Int>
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

@Composable
internal fun LegacyMigrationBannerCard(
    bridge: LegacyMigrationUiBridge,
    onInstallNavidromePlugin: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pendingCount by bridge.pendingLegacyCount.collectAsStateWithLifecycle()
    val pluginInstalled by bridge.isNavidromePluginInstalled.collectAsStateWithLifecycle()
    if (pendingCount <= 0) return

    val colors = AmTheme.colors
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val scope = rememberCoroutineScope()
    var isMigrating by remember { mutableStateOf(false) }

    val title = stringResource(R.string.server_legacy_migration_title, pendingCount)
    val body = if (pluginInstalled) {
        stringResource(R.string.server_legacy_migration_ready_body)
    } else {
        stringResource(R.string.server_legacy_migration_install_body, pendingCount)
    }
    val actionLabel = when {
        isMigrating -> stringResource(R.string.server_legacy_migration_working)
        pluginInstalled -> stringResource(R.string.server_legacy_migration_action)
        else -> stringResource(R.string.server_legacy_migration_install_action)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("legacy_migration_banner")
            .automationTarget("servers.legacy_migration.banner"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WeiloMochiTipBanner(
            title = title,
            message = body,
            tone = if (pluginInstalled) WeiloTipBannerTone.Info else WeiloTipBannerTone.Warning,
            icon = if (isMigrating) {
                { WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary) }
            } else {
                null
            },
            actionLabel = actionLabel,
            onAction = {
                if (isMigrating) return@WeiloMochiTipBanner
                if (!pluginInstalled) {
                    onInstallNavidromePlugin()
                    return@WeiloMochiTipBanner
                }
                isMigrating = true
                scope.launch {
                    try {
                        val result = runSuspendCatching { bridge.migrateAll().getOrThrow() }
                        result.onSuccess { migrated ->
                            toastController.showSuccess(
                                context.getString(R.string.server_legacy_migration_success, migrated),
                            )
                        }.onFailure { err ->
                            val detail = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                            toastController.showError(
                                context.getString(R.string.server_legacy_migration_failed, detail),
                            )
                        }
                    } finally {
                        isMigrating = false
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("legacy_migration_action_btn")
                .automationTarget("servers.legacy_migration.action"),
        )
    }
}
