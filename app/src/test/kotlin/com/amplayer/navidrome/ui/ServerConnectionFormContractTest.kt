package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.subsonic.ServerDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerConnectionFormContractTest {

    @Test
    fun authModeMappingTagsAndSecretClearingStayConsistent() {
        assertEquals("server_auth_password", ServerFormContract.authOptionTag(0))
        assertEquals("server_auth_api_key", ServerFormContract.authOptionTag(1))
        assertEquals("server_fallback_url_input_0", ServerFormContract.fallbackInputTag(0))
        assertEquals("server_fallback_url_input_2", ServerFormContract.fallbackInputTag(2))

        for (mode in AuthMode.entries) {
            val idx = ServerFormContract.indexForAuthMode(mode)
            assertEquals(mode, ServerFormContract.authModeForIndex(idx))
        }

        assertEquals(
            "",
            ServerFormContract.resolveSecretAfterAuthModeChange(
                currentMode = AuthMode.SUBSONIC_TOKEN_SALT,
                nextMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                currentSecret = "my-password",
            ),
        )
        assertEquals(
            "",
            ServerFormContract.resolveSecretAfterAuthModeChange(
                currentMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                nextMode = AuthMode.SUBSONIC_TOKEN_SALT,
                currentSecret = "my-api-key",
            ),
        )
        assertEquals(
            "unchanged-secret",
            ServerFormContract.resolveSecretAfterAuthModeChange(
                currentMode = AuthMode.SUBSONIC_TOKEN_SALT,
                nextMode = AuthMode.SUBSONIC_TOKEN_SALT,
                currentSecret = "unchanged-secret",
            ),
        )
    }

    @Test
    fun formLockDisablesDuringSubmitOrPendingTofuChallenge() {
        assertTrue(ServerFormContract.isFormEnabled(ServerFormUiState()))
        assertFalse(ServerFormContract.isFormEnabled(ServerFormUiState(isSubmitting = true)))
        assertFalse(
            ServerFormContract.isFormEnabled(
                ServerFormUiState(
                    pendingTofuCert = PendingTofuCertificate(
                        draft = ServerDraft(
                            name = "NAS",
                            primaryUrl = "https://nas.example.com",
                            username = "alice",
                            secret = "secret",
                        ),
                        sha256Fingerprint = "AA:BB",
                        subject = "CN=nas.example.com",
                        issuer = "CN=nas.example.com",
                    ),
                ),
            ),
        )
    }

    @Test
    fun errorVisibilityStateDismissesOnEditAndReshowsOnRetryOrNewError() {
        val state = ServerFormErrorVisibilityState()

        state.sync(errorMessage = "Enter URL", isSubmitting = false)
        assertEquals("Enter URL", state.displayedError("Enter URL"))
        assertNull(state.displayedError("   "))

        // User edits any field -> stale error disappears immediately and stays hidden on recomposition.
        state.dismiss()
        state.sync(errorMessage = "Enter URL", isSubmitting = false)
        assertNull(state.displayedError("Enter URL"))

        // Retrying submission resets dismissal even if validation returns the identical string.
        state.resetForSubmission()
        state.sync(errorMessage = "Enter URL", isSubmitting = false)
        assertEquals("Enter URL", state.displayedError("Enter URL"))

        // Dismiss again, then receive a different error string -> automatically visible again.
        state.dismiss()
        assertNull(state.displayedError("Enter URL"))
        state.sync(errorMessage = "Auth failed", isSubmitting = false)
        assertEquals("Auth failed", state.displayedError("Auth failed"))

        // Dismiss, then start submitting -> next error is visible.
        state.dismiss()
        state.sync(errorMessage = null, isSubmitting = true)
        state.sync(errorMessage = "Auth failed", isSubmitting = false)
        assertEquals("Auth failed", state.displayedError("Auth failed"))
    }
}
