package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginContentRefreshPolicyTest {

    private val pluginServerId = ServerId("plugin:dev-hotreload")
    private val baseCaps = SourceCapabilities(
        supportsSearch = true,
        supportsHomeFeed = true,
    )

    private fun key(
        serverId: ServerId = pluginServerId,
        sourceReady: Boolean = true,
        pluginVersion: String? = "1.0.0",
        capabilities: SourceCapabilities = baseCaps,
        contentSha256: String? = null,
        pluginUpdatedAtEpochMs: Long? = null,
    ) = LibraryBrowseViewModel.PluginSessionAuthKey(
        serverId = serverId,
        authRevision = 1L,
        isLoggedIn = true,
        supportsUserAuth = true,
        capabilities = capabilities,
        sourceReady = sourceReady,
        pluginVersion = pluginVersion,
        contentSha256 = contentSha256,
        pluginUpdatedAtEpochMs = pluginUpdatedAtEpochMs,
    )

    @Test
    fun `same version with changed contentSha256 triggers forced home refresh`() {
        val before = key(pluginVersion = "1.2.0", contentSha256 = "aaaa1111")
        val after = key(pluginVersion = "1.2.0", contentSha256 = "bbbb2222")

        assertTrue(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = after,
            ),
        )
        assertTrue(
            LibraryBrowseViewModel.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = after,
            ),
        )
    }

    @Test
    fun `same version with identical contentSha256 does not trigger forced refresh`() {
        val before = key(pluginVersion = "1.2.0", contentSha256 = "aabbccdd")
        val afterSame = key(pluginVersion = "1.2.0", contentSha256 = "aabbccdd")
        val afterUppercase = key(pluginVersion = "1.2.0", contentSha256 = "  AABBCCDD  ")

        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = afterSame,
            ),
        )
        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = afterUppercase,
            ),
        )
    }

    @Test
    fun `legacy null digest replaced by hashed same-version build triggers refresh when already ready`() {
        val legacyReady = key(pluginVersion = "1.2.0", contentSha256 = null)
        val hashedReady = key(pluginVersion = "1.2.0", contentSha256 = "1234abcd")

        assertTrue(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = legacyReady,
                next = hashedReady,
            ),
        )
    }

    @Test
    fun `cold start becoming ready does not spuriously force refresh on contentSha256`() {
        val coldNotReady = key(sourceReady = false, pluginVersion = "1.2.0", contentSha256 = null)
        val coldReady = key(sourceReady = true, pluginVersion = "1.2.0", contentSha256 = "1234abcd")

        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = coldNotReady,
                next = coldReady,
            ),
        )
    }

    @Test
    fun `non-ready target or different server never triggers forced refresh`() {
        val before = key(pluginVersion = "1.2.0", contentSha256 = "aaaa1111")

        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = key(sourceReady = false, pluginVersion = "1.2.0", contentSha256 = "bbbb2222"),
            ),
        )
        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = key(serverId = ServerId("plugin:other"), pluginVersion = "1.2.0", contentSha256 = "bbbb2222"),
            ),
        )
        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = null,
                next = before,
            ),
        )
    }

    @Test
    fun `normalizeContentSha256 trims lowercases and collapses blank values to null`() {
        assertNull(PluginContentRefreshPolicy.normalizeContentSha256(null))
        assertNull(PluginContentRefreshPolicy.normalizeContentSha256("   "))
        assertEquals("deadbeef", PluginContentRefreshPolicy.normalizeContentSha256("  DeAdBeEf \n"))
    }

    @Test
    fun `same version and identical contentSha256 with changed pluginUpdatedAtEpochMs forces home refresh`() {
        val before = key(
            pluginVersion = "1.2.0",
            contentSha256 = "aabbccdd",
            pluginUpdatedAtEpochMs = 1_000L,
        )
        val afterHotReload = key(
            pluginVersion = "1.2.0",
            contentSha256 = "aabbccdd",
            pluginUpdatedAtEpochMs = 2_000L,
        )
        val afterUnchanged = key(
            pluginVersion = "1.2.0",
            contentSha256 = "aabbccdd",
            pluginUpdatedAtEpochMs = 1_000L,
        )
        val coldNotReady = key(
            sourceReady = false,
            pluginVersion = "1.2.0",
            contentSha256 = "aabbccdd",
            pluginUpdatedAtEpochMs = 1_000L,
        )

        assertTrue(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = afterHotReload,
            ),
        )
        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = before,
                next = afterUnchanged,
            ),
        )
        assertFalse(
            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(
                previous = coldNotReady,
                next = afterHotReload,
            ),
        )
    }

    @Test
    fun `BrowseRefreshSlot bumps request token before cancelling active job`() {
        val slot = BrowseRefreshSlot()
        val token1 = slot.nextToken()
        assertTrue(slot.isCurrentToken(token1))

        var tokenWasAlreadyStaleOnCancel = false
        val job = kotlinx.coroutines.Job()
        job.invokeOnCompletion {
            tokenWasAlreadyStaleOnCancel = !slot.isCurrentToken(token1)
        }
        slot.activeJob = job

        slot.cancelActive()
        assertTrue(job.isCancelled)
        assertNull(slot.activeJob)
        assertFalse(slot.isCurrentToken(token1))
        assertTrue("cancelActive must invalidate token before cancelling activeJob", tokenWasAlreadyStaleOnCancel)

        val token2 = slot.nextToken()
        assertTrue(token2 > token1)
        assertTrue(slot.isCurrentToken(token2))
    }
}
