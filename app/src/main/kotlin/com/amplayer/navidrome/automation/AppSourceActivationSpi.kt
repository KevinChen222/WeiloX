package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.plugins.SourceActivationOutcome
import com.amplayer.navidrome.core.automation.plugins.SourceActivationSpi
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Host implementation of [SourceActivationSpi] switching the active source directly through
 * [ServerSessionCoordinator] and [ServerRepository] without driving UI navigation or blocking
 * on UI watchdog transitions.
 */
@Singleton
class AppSourceActivationSpi internal constructor(
    private val serverRepository: ServerRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val pluginManager: PluginManager?,
    private val hostBridge: UiAutomationHostBridge?,
    private val settlePollAttempts: Int = DEFAULT_SETTLE_POLL_ATTEMPTS,
    private val settlePollIntervalMs: Long = DEFAULT_SETTLE_POLL_INTERVAL_MS,
) : SourceActivationSpi {

    @Inject
    constructor(
        serverRepository: ServerRepository,
        sessionCoordinator: ServerSessionCoordinator,
        optionalPluginManager: Optional<PluginManager>,
        optionalHostBridge: Optional<UiAutomationHostBridge>,
    ) : this(
        serverRepository = serverRepository,
        sessionCoordinator = sessionCoordinator,
        pluginManager = optionalPluginManager.orElse(null),
        hostBridge = optionalHostBridge.orElse(null),
    )

    override suspend fun activateSource(
        serverId: String,
        silent: Boolean,
    ): SourceActivationOutcome {
        val cleanId = serverId.trim()
        if (cleanId.isEmpty()) {
            return SourceActivationOutcome(
                ok = false,
                silent = silent,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Target serverId must not be blank",
            )
        }
        val targetId = ServerId(cleanId)
        val serverReady = ensureTargetServerExists(targetId)
        if (!serverReady.ok) {
            return serverReady.copy(silent = silent)
        }

        val persistedActiveId = runSuspendCatching { serverRepository.activeServer.first()?.id }.getOrNull()
        val previousId = sessionCoordinator.currentServerId() ?: persistedActiveId
        val serverKind = classifyServerKind(targetId)

        if (previousId == targetId && persistedActiveId == targetId) {
            return SourceActivationOutcome(
                ok = true,
                activeServerId = targetId.value,
                previousServerId = previousId.value,
                serverKind = serverKind,
                switched = false,
                alreadyActive = true,
                silent = silent,
                settled = true,
                sessionEpoch = sessionCoordinator.currentEpoch(),
            )
        }

        val nextEpoch = if (sessionCoordinator.isActiveServer(targetId)) {
            sessionCoordinator.currentEpoch()
        } else {
            sessionCoordinator.prepareSwitch(targetId)
        }

        val persistOutcome = runSuspendCatching {
            serverRepository.setActiveServer(targetId)
        }
        if (persistOutcome.isFailure) {
            val err = persistOutcome.exceptionOrNull()
            return SourceActivationOutcome(
                ok = false,
                activeServerId = previousId?.value,
                previousServerId = previousId?.value,
                serverKind = serverKind,
                switched = false,
                silent = silent,
                settled = false,
                sessionEpoch = nextEpoch,
                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                message = err?.message ?: "Failed to persist active source",
            )
        }

        val confirmedActive = runSuspendCatching { serverRepository.activeServer.first()?.id }.getOrNull()
        if (confirmedActive != targetId) {
            return SourceActivationOutcome(
                ok = false,
                activeServerId = confirmedActive?.value,
                previousServerId = previousId?.value,
                serverKind = serverKind,
                switched = false,
                silent = silent,
                settled = false,
                sessionEpoch = sessionCoordinator.currentEpoch(),
                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                message = "Active source did not transition to '$cleanId'",
            )
        }

        val settled = if (silent) {
            true
        } else {
            awaitUiActiveSourceIfAttached(targetId)
        }

        return SourceActivationOutcome(
            ok = true,
            activeServerId = targetId.value,
            previousServerId = previousId?.value,
            serverKind = serverKind,
            switched = true,
            alreadyActive = false,
            silent = silent,
            settled = settled,
            sessionEpoch = sessionCoordinator.currentEpoch(),
        )
    }

    private suspend fun ensureTargetServerExists(targetId: ServerId): SourceActivationOutcome {
        val configuredServers = runSuspendCatching { serverRepository.servers.first() }
            .getOrElse { err ->
                return SourceActivationOutcome(
                    ok = false,
                    errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                    message = err.message ?: "Unable to read configured sources",
                )
            }
        if (configuredServers.any { it.id == targetId }) {
            return SourceActivationOutcome(ok = true)
        }

        val plugin = pluginManager?.installedPlugins?.value?.firstOrNull { it.serverId == targetId }
        if (plugin != null) {
            if (!plugin.isPrimarySource) {
                return SourceActivationOutcome(
                    ok = false,
                    errorCode = AutomationErrorCodes.BAD_REQUEST,
                    message = "Plugin '${plugin.pluginId}' is not a primary music source",
                )
            }
            if (!plugin.enabled) {
                return SourceActivationOutcome(
                    ok = false,
                    errorCode = AutomationErrorCodes.NOT_FOUND,
                    message = "Plugin source '${plugin.pluginId}' is disabled",
                )
            }
            val saved = runSuspendCatching {
                serverRepository.savePluginServer(
                    serverId = plugin.serverId,
                    name = plugin.name,
                    activateImmediately = false,
                ).getOrThrow()
            }
            return if (saved.isSuccess) {
                SourceActivationOutcome(ok = true)
            } else {
                SourceActivationOutcome(
                    ok = false,
                    errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                    message = saved.exceptionOrNull()?.message ?: "Failed to register plugin source",
                )
            }
        }

        return SourceActivationOutcome(
            ok = false,
            errorCode = AutomationErrorCodes.NOT_FOUND,
            message = "Unknown source '${targetId.value}'",
        )
    }

    private suspend fun awaitUiActiveSourceIfAttached(targetId: ServerId): Boolean {
        val bridge = hostBridge ?: return true
        val initial = bridge.currentSnapshot()
        if (initial.activeSourceId == targetId.value) return true
        // When the UI shell is detached (headless/background startup), do not stall waiting for Compose.
        if (initial.revision == 0L && initial.activeSourceId == null) return true
        repeat(settlePollAttempts) {
            delay(settlePollIntervalMs)
            if (bridge.currentSnapshot().activeSourceId == targetId.value) return true
        }
        return bridge.currentSnapshot().activeSourceId == targetId.value
    }

    private fun classifyServerKind(serverId: ServerId): String = when {
        serverId.isLocalFolderId -> AppAutomationStateProvider.SERVER_KIND_LOCAL_FOLDER
        serverId.isPluginId -> AppAutomationStateProvider.SERVER_KIND_PLUGIN
        else -> AppAutomationStateProvider.SERVER_KIND_LEGACY_SUBSONIC
    }

    companion object {
        private const val DEFAULT_SETTLE_POLL_ATTEMPTS: Int = 60
        private const val DEFAULT_SETTLE_POLL_INTERVAL_MS: Long = 25L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppSourceActivationModule {

    @Binds
    @Singleton
    abstract fun bindSourceActivationSpi(
        impl: AppSourceActivationSpi,
    ): SourceActivationSpi
}
