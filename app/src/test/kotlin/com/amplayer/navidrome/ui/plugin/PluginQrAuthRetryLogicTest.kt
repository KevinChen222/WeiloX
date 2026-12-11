package com.amplayer.navidrome.ui.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginQrAuthRetryLogicTest {

    @Test
    fun `default QR quiet zone is bumped to 4 modules for reliable scanning`() {
        assertEquals(4, DEFAULT_QR_QUIET_ZONE_MODULES)
    }

    @Test
    fun `resolveQrPollFailureStep tolerates up to 4 transient failures before entering ERROR on 5th`() {
        var state = QrPanelState(
            phase = QrPanelPhase.WAITING,
            qrUrl = "https://example.invalid/qr/demo",
            remainingFraction = 0.8f,
        )
        var consecutiveErrors = 0

        for (attempt in 1 until MAX_CONSECUTIVE_QR_POLL_ERRORS) {
            val step = resolveQrPollFailureStep(
                currentState = state,
                previousConsecutiveErrors = consecutiveErrors,
                errorMessage = "SocketTimeoutException",
                remainingFraction = 0.7f,
            )
            assertEquals(attempt, step.consecutiveErrors)
            assertFalse(step.shouldStopPolling)
            assertEquals(QrPanelPhase.WAITING, step.nextState.phase)
            state = step.nextState
            consecutiveErrors = step.consecutiveErrors
        }

        val finalStep = resolveQrPollFailureStep(
            currentState = state,
            previousConsecutiveErrors = consecutiveErrors,
            errorMessage = "Network unreachable",
            remainingFraction = 0.6f,
        )
        assertEquals(MAX_CONSECUTIVE_QR_POLL_ERRORS, finalStep.consecutiveErrors)
        assertTrue(finalStep.shouldStopPolling)
        assertEquals(QrPanelPhase.ERROR, finalStep.nextState.phase)
        assertEquals("Network unreachable", finalStep.nextState.message)
    }

    @Test
    fun `shouldDimQrPlate and shouldShowQrRefreshOverlay cover ERROR and EXPIRED states`() {
        assertFalse(shouldDimQrPlate(QrPanelPhase.LOADING))
        assertFalse(shouldDimQrPlate(QrPanelPhase.WAITING))
        assertTrue(shouldDimQrPlate(QrPanelPhase.SCANNED))
        assertTrue(shouldDimQrPlate(QrPanelPhase.AUTHORIZED))
        assertTrue(shouldDimQrPlate(QrPanelPhase.EXPIRED))
        assertTrue(shouldDimQrPlate(QrPanelPhase.ERROR))

        assertFalse(shouldShowQrRefreshOverlay(QrPanelPhase.LOADING))
        assertFalse(shouldShowQrRefreshOverlay(QrPanelPhase.WAITING))
        assertFalse(shouldShowQrRefreshOverlay(QrPanelPhase.SCANNED))
        assertFalse(shouldShowQrRefreshOverlay(QrPanelPhase.AUTHORIZED))
        assertTrue(shouldShowQrRefreshOverlay(QrPanelPhase.EXPIRED))
        assertTrue(shouldShowQrRefreshOverlay(QrPanelPhase.ERROR))
    }
}
