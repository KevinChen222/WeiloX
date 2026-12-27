package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Scope-gated automation tool (`source.activate`) exposed identically over ADB `--method invoke`,
 * `/v1/tools`, and loopback MCP (`tools/list` + `tools/call`) so scripts can switch the active
 * music source directly without UI navigation or watchdog stalls.
 */
@Singleton
class SourceActivateToolContributor private constructor(
    private val spi: SourceActivationSpi?,
) : AutomationToolContributor {

    @Inject
    constructor(
        optionalSpi: Optional<SourceActivationSpi>,
    ) : this(optionalSpi.orElse(null))

    override val descriptor: AutomationToolDescriptor = AutomationToolDescriptor(
        id = SourceActivateToolNames.SOURCE_ACTIVATE,
        description = "Switch the active music source by serverId without UI navigation stalls",
        parametersSchema = listOf(
            UiTargetParamSpec(
                name = SourceActivateToolNames.ARG_SERVER_ID,
                type = "string",
                required = true,
                description = "Target source serverId (for example local_folder:..., plugin:..., or configured server id)",
            ),
            UiTargetParamSpec(
                name = SourceActivateToolNames.ARG_SILENT,
                type = "bool",
                required = false,
                description = "Skip waiting for UI snapshot settle after committing the active source (default false)",
            ),
        ),
        returnSchema = "SourceActivateToolResponse",
        requiredScopes = listOf(AdbAutomationScope.UI_ACT.wireName),
        sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
    )

    override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
        val serverId = request.arguments[SourceActivateToolNames.ARG_SERVER_ID]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Missing required argument 'serverId'",
            )

        val silent = parseBooleanArg(request.arguments[SourceActivateToolNames.ARG_SILENT])
            ?: return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Invalid boolean argument 'silent'; expected true or false",
            )

        val activationSpi = spi ?: return errorResult(
            requestId = request.requestId,
            errorCode = AutomationErrorCodes.NOT_IMPLEMENTED,
            message = "Source activation SPI is unavailable",
        )

        val outcome = runSuspendCatching {
            activationSpi.activateSource(serverId = serverId, silent = silent)
        }.getOrElse { err ->
            return errorResult(
                requestId = request.requestId,
                errorCode = AutomationErrorCodes.EXECUTION_FAILED,
                message = err.message ?: err.javaClass.simpleName,
            )
        }

        val response = SourceActivateToolResponse(
            ok = outcome.ok,
            requestId = request.requestId,
            activeServerId = outcome.activeServerId,
            previousServerId = outcome.previousServerId,
            serverKind = outcome.serverKind,
            switched = outcome.switched,
            alreadyActive = outcome.alreadyActive,
            silent = outcome.silent,
            settled = outcome.settled,
            sessionEpoch = outcome.sessionEpoch,
            errorCode = outcome.errorCode,
            message = AdbPluginInstallRedactor.sanitizeText(outcome.message),
        )
        return AutomationToolResult(
            ok = outcome.ok,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = outcome.errorCode,
            message = response.message,
            mutationCommitted = outcome.ok && outcome.switched,
        )
    }

    private fun parseBooleanArg(raw: String?): Boolean? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (cleaned.isEmpty()) return false
        return when (cleaned) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
    }

    private fun errorResult(
        requestId: String,
        errorCode: String,
        message: String,
    ): AutomationToolResult {
        val safeMessage = AdbPluginInstallRedactor.sanitizeText(message) ?: errorCode
        val response = SourceActivateToolResponse(
            ok = false,
            requestId = requestId,
            errorCode = errorCode,
            message = safeMessage,
        )
        return AutomationToolResult(
            ok = false,
            payloadJson = AutomationJson.encodeToString(response),
            errorCode = errorCode,
            message = safeMessage,
            mutationCommitted = false,
        )
    }

    companion object {
        fun createForTesting(spi: SourceActivationSpi?): SourceActivateToolContributor =
            SourceActivateToolContributor(spi)
    }
}

/**
 * Self-contained Hilt bindings for `source.activate` so `:core:automation` stays decoupled from
 * `:app` storage and UI modules while exposing the tool to both ADB `invoke` and loopback MCP.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SourceActivateAutomationModule {

    @BindsOptionalOf
    abstract fun bindOptionalSourceActivationSpi(): SourceActivationSpi

    @Binds
    @IntoSet
    abstract fun bindSourceActivateTool(
        impl: SourceActivateToolContributor,
    ): AutomationToolContributor
}
