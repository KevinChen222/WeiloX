package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallErrorCodes as Codes
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallRedactor as Redactor
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleState
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallSecurityDelta
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo

/**
 * Builds redacted wire payloads for non-terminal (`pending`, `confirmation_required`) and
 * `GET /v1/install/pending` plugin install responses without exposing local paths or secrets.
 */
internal object AdbPluginInstallResultBuilder {

    fun confirmationHint(lifecycle: AutomationLifecycleState): Pair<Boolean, String> {
        val hint = if (!lifecycle.isForeground || lifecycle.isKeyguardLocked || !lifecycle.isInteractive) {
            Codes.HINT_APP_NOT_IN_FOREGROUND
        } else {
            Codes.HINT_AWAITING_USER_CONFIRMATION
        }
        return lifecycle.isForeground to hint
    }

    fun buildPendingResult(
        record: PluginInstallRequestRecord,
        nowMs: Long,
        resultTtlMs: Long,
        lifecycle: AutomationLifecycleState,
    ): AdbPluginInstallResult {
        val remainingMs = (record.createdAtElapsedMs + resultTtlMs - nowMs).coerceAtLeast(0L)
        val hint = if (record.uploadStarted) Codes.HINT_PROCESSING_IN_PROGRESS else Codes.HINT_UPLOAD_IN_PROGRESS
        return AdbPluginInstallResult(
            requestId = record.requestId,
            ok = false,
            status = AdbPluginInstallStatus.PENDING,
            remainingTtlMs = remainingMs,
            isForeground = lifecycle.isForeground,
            hint = hint,
        )
    }

    fun buildConfirmationRequiredResult(
        requestId: String,
        pending: PendingInstallEntry,
        nowMs: Long,
        lifecycle: AutomationLifecycleState,
    ): AdbPluginInstallResult {
        val (isForeground, hint) = confirmationHint(lifecycle)
        val remainingMs = (pending.uiModel.expiresAtElapsedMs - nowMs).coerceAtLeast(0L)
        return AdbPluginInstallResult(
            requestId = requestId,
            ok = false,
            status = AdbPluginInstallStatus.CONFIRMATION_REQUIRED,
            pluginId = pending.preview.pluginId,
            packageId = pending.preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR),
            supportsMultiInstance = pending.preview.supportsMultiInstance,
            previousVersion = pending.existing?.version,
            version = pending.preview.version,
            contentSha256 = pending.preview.sha256Digest,
            contentChanged = true,
            securityDelta = pending.securityDelta.toAdbDto(),
            remainingTtlMs = remainingMs,
            isForeground = isForeground,
            warnings = Redactor.sanitizeWarnings(pending.preview.warnings),
            hint = hint,
        )
    }

    fun buildPendingConfirmationItem(
        record: PluginInstallRequestRecord,
        pending: PendingInstallEntry,
        nowMs: Long,
        lifecycle: AutomationLifecycleState,
    ): AdbPendingPluginInstallItemDto {
        val (isForeground, hint) = confirmationHint(lifecycle)
        val remainingMs = (pending.uiModel.expiresAtElapsedMs - nowMs).coerceAtLeast(0L)
        return AdbPendingPluginInstallItemDto(
            requestId = record.requestId,
            status = AdbPluginInstallStatus.CONFIRMATION_REQUIRED,
            previewOnly = record.previewOnly,
            pluginId = pending.preview.pluginId,
            packageId = pending.preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR),
            pluginName = Redactor.sanitizeText(pending.preview.name),
            previousVersion = pending.existing?.version,
            version = pending.preview.version,
            contentSha256 = pending.preview.sha256Digest,
            supportsMultiInstance = pending.preview.supportsMultiInstance,
            isUpdate = pending.existing != null,
            securityDelta = pending.securityDelta.toAdbDto(),
            warnings = Redactor.sanitizeWarnings(pending.preview.warnings),
            remainingTtlMs = remainingMs,
            isForeground = isForeground,
            hint = hint,
        )
    }

    fun buildInFlightPendingItem(
        record: PluginInstallRequestRecord,
        nowMs: Long,
        resultTtlMs: Long,
        lifecycle: AutomationLifecycleState,
    ): AdbPendingPluginInstallItemDto {
        val remainingMs = (record.createdAtElapsedMs + resultTtlMs - nowMs).coerceAtLeast(0L)
        val hint = if (record.uploadStarted) Codes.HINT_PROCESSING_IN_PROGRESS else Codes.HINT_UPLOAD_IN_PROGRESS
        return AdbPendingPluginInstallItemDto(
            requestId = record.requestId,
            status = AdbPluginInstallStatus.PENDING,
            previewOnly = record.previewOnly,
            remainingTtlMs = remainingMs,
            isForeground = lifecycle.isForeground,
            hint = hint,
        )
    }

    fun buildValidatedResult(
        requestId: String,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
    ): AdbPluginInstallResult = AdbPluginInstallResult(
        requestId = requestId,
        ok = true,
        status = AdbPluginInstallStatus.VALIDATED,
        pluginId = preview.pluginId,
        packageId = preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR),
        supportsMultiInstance = preview.supportsMultiInstance,
        previousVersion = existing?.version,
        version = preview.version,
        contentSha256 = preview.sha256Digest,
        contentChanged = !PluginInstallSecurityDelta.isContentUnchanged(existing, preview.sha256Digest),
        enabled = existing?.enabled,
        securityDelta = delta.toAdbDto(),
        warnings = Redactor.sanitizeWarnings(preview.warnings),
    )

    fun buildUnchangedResult(
        requestId: String,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
    ): AdbPluginInstallResult = AdbPluginInstallResult(
        requestId = requestId,
        ok = true,
        status = AdbPluginInstallStatus.UNCHANGED,
        pluginId = preview.pluginId,
        packageId = preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR),
        supportsMultiInstance = preview.supportsMultiInstance,
        previousVersion = existing?.version,
        version = existing?.version ?: preview.version,
        contentSha256 = preview.sha256Digest,
        contentChanged = false,
        enabled = existing?.enabled,
        securityDelta = delta.toAdbDto(),
        warnings = Redactor.sanitizeWarnings(preview.warnings),
    )

    fun buildCommittedResult(
        requestId: String,
        imported: PluginImportResult,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
    ): AdbPluginInstallResult {
        val resolvedPkgId = imported.installedPackage?.packageId ?: imported.plugin.packageId
        val resolvedMulti = imported.installedPackage?.supportsMultiInstance ?: preview.supportsMultiInstance
        return AdbPluginInstallResult(
            requestId = requestId,
            ok = true,
            status = if (imported.replacedExisting || existing != null) {
                AdbPluginInstallStatus.UPDATED
            } else {
                AdbPluginInstallStatus.INSTALLED
            },
            pluginId = imported.plugin.pluginId,
            packageId = resolvedPkgId,
            supportsMultiInstance = resolvedMulti,
            previousVersion = existing?.version,
            version = imported.plugin.version ?: preview.version,
            contentSha256 = imported.plugin.contentSha256 ?: preview.sha256Digest,
            contentChanged = true,
            enabled = if (imported.createdInstance) imported.plugin.enabled else null,
            securityDelta = delta.toAdbDto(),
            warnings = Redactor.sanitizeWarnings(imported.warnings.ifEmpty { preview.warnings }),
        )
    }

    fun findExistingForPreview(manager: PluginManager, preview: PluginPreviewInfo): InstalledPlugin? {
        val direct = manager.installedPlugins.value.firstOrNull { it.pluginId == preview.pluginId }
        if (direct != null) return direct
        val packageId = preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
        val pkg = manager.installedPackages.value.firstOrNull { it.packageId == packageId } ?: return null
        return InstalledPlugin(
            pluginId = pkg.packageId, serverId = ServerId.forPlugin(pkg.packageId), name = pkg.name,
            author = pkg.author, version = pkg.version, srcUrl = pkg.srcUrl, kind = pkg.kind,
            capabilities = pkg.capabilities, authSpec = pkg.authSpec, networkPolicy = pkg.networkPolicy,
            requestPolicy = pkg.requestPolicy, packageFormat = pkg.packageFormat,
            packageFileCount = pkg.packageFileCount, contentSha256 = pkg.contentSha256,
            packageId = pkg.packageId, supportsMultiInstance = pkg.supportsMultiInstance,
        )
    }
}
