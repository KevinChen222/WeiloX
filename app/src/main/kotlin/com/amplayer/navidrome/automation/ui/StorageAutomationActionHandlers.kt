package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.ui.settings.encryptedSegmentCachePresets
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Semantic `set_option` handler for Storage & Cache automation targets.
 */
internal object StorageAutomationActionHandlers {
    private const val STATE_UPDATE_TIMEOUT_MS: Long = 1_500L

    suspend fun handleEncryptedSegmentCacheQuotaOption(
        bindings: AppShellAutomationBindings?,
        rawOption: String,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        if (bindings == null) {
            return UiActionExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
                message = "UI shell is not attached",
            )
        }
        val desiredMb = parseQuotaOptionMb(rawOption)
            ?: return UiActionExecutionOutcome(
                ok = false,
                visible = visible,
                boundsDp = boundsDp,
                errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Unsupported encrypted_segment_cache_quota '$rawOption'; expected 0, 256, 512, 1024, or 2048",
            )
        val currentMb = bindings.downloadsViewModel.playbackSettings.value.encryptedSegmentCacheQuotaMb
        if (currentMb == desiredMb) {
            return UiActionExecutionOutcome(
                ok = true,
                actionExecuted = false,
                executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                visible = visible,
                enabled = true,
                value = currentMb.toString(),
                boundsDp = boundsDp,
                mutationCommitted = false,
            )
        }
        bindings.downloadsViewModel.updateEncryptedSegmentCacheQuotaMb(desiredMb)
        val settled = withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
            bindings.downloadsViewModel.playbackSettings
                .first { it.encryptedSegmentCacheQuotaMb == desiredMb }
                .encryptedSegmentCacheQuotaMb
        } ?: bindings.downloadsViewModel.playbackSettings.value.encryptedSegmentCacheQuotaMb
        return UiActionExecutionOutcome(
            ok = settled == desiredMb,
            actionExecuted = true,
            executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
            visible = visible,
            enabled = true,
            value = settled.toString(),
            boundsDp = boundsDp,
            mutationCommitted = settled == desiredMb,
            errorCode = if (settled == desiredMb) null else UiNavErrorCodes.TIMEOUT,
            message = if (settled == desiredMb) null else "Timed out waiting for encrypted_segment_cache_quota=$desiredMb",
        )
    }

    internal fun parseQuotaOptionMb(raw: String): Int? {
        val cleaned = raw.trim().lowercase(Locale.ROOT).replace(" ", "")
        return when (cleaned) {
            "0", "0mb", "0mib", "off", "disabled" -> 0
            "256", "256mb", "256mib" -> 256
            "512", "512mb", "512mib" -> 512
            "1024", "1024mb", "1024mib", "1gb", "1gib" -> 1024
            "2048", "2048mb", "2048mib", "2gb", "2gib" -> 2048
            else -> cleaned.toIntOrNull()?.takeIf { it in encryptedSegmentCachePresets }
        }
    }
}
