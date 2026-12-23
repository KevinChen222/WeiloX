package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginTestEntityRefCacheTest {

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Test
    fun `issues opaque handles keeps sourcePayloadJson private and enforces plugin server account isolation`() {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val cache = PluginTestEntityRefCache.createForTesting(clock = clock, sessionManager = sessionManager, ttlMs = 60_000L)

        val summaries = cache.putAll(
            pluginId = "mf_a",
            serverId = "plugin:mf_a",
            accountRef = "acct_1",
            entities = listOf(
                PluginTestProducedEntity(
                    kind = PluginTestEntityKind.SONG,
                    entityId = "song_42",
                    title = "Blue in Green",
                    sourcePayloadJson = "{\"secretTrackSignature\":\"opaque_private_blob\"}",
                ),
            ),
            runId = "ptf_1",
        )
        assertEquals(1, summaries.size)
        val refId = summaries.single().refId
        assertTrue(refId.startsWith(PluginTestEntityRefCache.REF_PREFIX))
        assertFalse(summaries.single().toString().contains("opaque_private_blob"))

        val found = cache.resolve("mf_a", "plugin:mf_a", "acct_1", refId)
        assertTrue(found is EntityRefLookupResult.Found)
        assertEquals(
            "{\"secretTrackSignature\":\"opaque_private_blob\"}",
            (found as EntityRefLookupResult.Found).entity.sourcePayloadJson,
        )
        assertFalse(found.entity.toString().contains("opaque_private_blob"))

        // Different plugin or account must fail with ScopeMismatch.
        assertTrue(cache.resolve("mf_b", "plugin:mf_b", "acct_1", refId) is EntityRefLookupResult.ScopeMismatch)
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_2", refId) is EntityRefLookupResult.ScopeMismatch)
    }

    @Test
    fun `evicts on TTL expiry capacity bounds plugin switch account change run cancel and session revocation`() {
        val clock = FakeClock(nowMs = 1_000L)
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val cache = PluginTestEntityRefCache.createForTesting(
            clock = clock,
            sessionManager = sessionManager,
            ttlMs = 10_000L,
            maxScopes = 4,
            maxEntriesPerScope = 2,
        )

        val refs = cache.putAll(
            pluginId = "mf_a",
            serverId = "plugin:mf_a",
            accountRef = "acct_1",
            entities = listOf(
                PluginTestProducedEntity(PluginTestEntityKind.SONG, "s1", "One"),
                PluginTestProducedEntity(PluginTestEntityKind.SONG, "s2", "Two"),
                PluginTestProducedEntity(PluginTestEntityKind.SONG, "s3", "Three"),
            ),
            runId = "ptf_run_a",
        )
        // Bounded capacity of 2 evicts oldest ref.
        assertEquals(2, cache.size())
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_1", refs[0].refId) is EntityRefLookupResult.Unknown)
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_1", refs[2].refId) is EntityRefLookupResult.Found)

        // TTL expiry.
        clock.nowMs += 10_000L
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_1", refs[2].refId) is EntityRefLookupResult.Expired)

        // Run cancel invalidation.
        val runRef = cache.putAll(
            "mf_a", "plugin:mf_a", "acct_1",
            listOf(PluginTestProducedEntity(PluginTestEntityKind.ALBUM, "a1", "Kind of Blue")),
            runId = "ptf_cancel_me",
        ).single().refId
        assertEquals(1, cache.invalidateRun("ptf_cancel_me"))
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_1", runRef) is EntityRefLookupResult.Unknown)

        // Account change invalidation.
        val acctRef = cache.putAll(
            "mf_a", "plugin:mf_a", "acct_1",
            listOf(PluginTestProducedEntity(PluginTestEntityKind.ARTIST, "ar1", "Miles")),
        ).single().refId
        assertEquals(1, cache.onAccountChanged("plugin:mf_a", "acct_2"))
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_1", acctRef) is EntityRefLookupResult.Unknown)

        // Session revocation clears all refs.
        val revRef = cache.putAll(
            "mf_a", "plugin:mf_a", "acct_2",
            listOf(PluginTestProducedEntity(PluginTestEntityKind.SONG, "s9", "So What")),
        ).single().refId
        sessionManager.revokeSession("user_revoked")
        assertEquals(0, cache.size())
        assertTrue(cache.resolve("mf_a", "plugin:mf_a", "acct_2", revRef) is EntityRefLookupResult.Unknown)
    }
}
