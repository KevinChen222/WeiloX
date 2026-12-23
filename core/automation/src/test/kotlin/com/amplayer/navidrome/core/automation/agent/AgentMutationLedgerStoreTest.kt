package com.amplayer.navidrome.core.automation.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentMutationLedgerStoreTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `completed write persists across simulated restart and returns already_completed for same fingerprint`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        var nowMs = 1_000_000L
        val store1 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { nowMs })
        val fp = AgentMutationLedgerStore.computeArgsFingerprint(
            tool = AgentPlaylistToolNames.CREATE_PLAYLIST,
            serverId = "plugin:demo",
            accountRef = "user-secret-raw-id",
            normalizedArgs = mapOf("name" to "Focus Mix", "songIds" to "s1,s2"),
        )

        val begin = store1.beginTransaction(
            requestId = "req-create-1",
            tool = AgentPlaylistToolNames.CREATE_PLAYLIST,
            argsFingerprint = fp,
            serverId = "plugin:demo",
            accountRef = "user-secret-raw-id",
            playlistName = "Focus Mix",
        )
        assertTrue(begin is LedgerTransactionDecision.Proceed)

        nowMs += 500L
        val completed = store1.completeTransaction(
            requestId = "req-create-1",
            mutationStatus = AgentPlaylistMutationStatus.CREATED,
            createdPlaylistId = "pl-42",
            playlistName = "Focus Mix",
            addedSongIds = listOf("s1", "s2"),
            skippedSongIds = listOf("s3"),
        )
        assertNotNull(completed)

        // Simulate app process kill and restart by creating a brand-new store on the same file.
        nowMs += 10_000L
        val store2 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { nowMs })
        val retry = store2.inspect("req-create-1", fp)
        assertTrue("Expected AlreadyCompleted after restart, got $retry", retry is LedgerTransactionDecision.AlreadyCompleted)
        val record = (retry as LedgerTransactionDecision.AlreadyCompleted).record
        assertEquals("pl-42", record.createdPlaylistId)
        assertEquals("Focus Mix", record.playlistName)
        assertEquals(listOf("s1", "s2"), record.addedSongIds)
        assertEquals(listOf("s3"), record.skippedSongIds)

        val retryBegin = store2.beginTransaction(
            requestId = "req-create-1",
            tool = AgentPlaylistToolNames.CREATE_PLAYLIST,
            argsFingerprint = fp,
            serverId = "plugin:demo",
            accountRef = "user-secret-raw-id",
            playlistName = "Focus Mix",
        )
        assertTrue(retryBegin is LedgerTransactionDecision.AlreadyCompleted)
    }

    @Test
    fun `same requestId with different argsFingerprint returns conflict across restart`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        val store1 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 5_000L })
        val fpA = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.CREATE_PLAYLIST, "srv-1", "acc-1", mapOf("name" to "Mix A", "songIds" to "s1"),
        )
        val fpB = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.CREATE_PLAYLIST, "srv-1", "acc-1", mapOf("name" to "Mix B", "songIds" to "s1,s2"),
        )

        store1.beginTransaction("req-conflict", AgentPlaylistToolNames.CREATE_PLAYLIST, fpA, "srv-1", "acc-1", playlistName = "Mix A")
        store1.completeTransaction("req-conflict", AgentPlaylistMutationStatus.CREATED, createdPlaylistId = "pl-1")

        val store2 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 6_000L })
        val decision = store2.inspect("req-conflict", fpB)
        assertTrue(decision is LedgerTransactionDecision.Conflict)
        assertEquals("pl-1", (decision as LedgerTransactionDecision.Conflict).existing.createdPlaylistId)
    }

    @Test
    fun `in-flight interrupted write surfaces as unverified after restart and preserves known playlistId`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        val store1 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 20_000L })
        val fp = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.MODIFY_PLAYLIST_TRACKS, "srv-1", "acc-1", mapOf("playlistId" to "pl-77", "addSongIds" to "s9"),
        )

        val begin = store1.beginTransaction(
            requestId = "req-inflight",
            tool = AgentPlaylistToolNames.MODIFY_PLAYLIST_TRACKS,
            argsFingerprint = fp,
            serverId = "srv-1",
            accountRef = "acc-1",
            initialPlaylistId = "pl-77",
            playlistName = "Night Drive",
        )
        assertTrue(begin is LedgerTransactionDecision.Proceed)

        // Process dies before completeTransaction is called.
        val storeAfterCrash = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 25_000L })
        val inspected = storeAfterCrash.inspect("req-inflight", fp)
        assertTrue(inspected is LedgerTransactionDecision.Unverified)
        val record = (inspected as LedgerTransactionDecision.Unverified).record
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, record.mutationStatus)
        assertEquals("pl-77", record.createdPlaylistId)
        assertEquals("Night Drive", record.playlistName)

        val dto = record.toToolResultDto()
        assertFalse(dto.ok)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, dto.mutationStatus)
        assertEquals("pl-77", dto.playlistId)
        assertEquals(AgentToolErrorCodes.UNVERIFIED_MUTATION, dto.errorCode)
    }

    @Test
    fun `partial failure preserves createdPlaylistId and exact track buckets across restart`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        val store1 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 50_000L })
        val fp = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.CREATE_PLAYLIST, "srv-1", "acc-1", mapOf("name" to "Gym", "songIds" to "s1,s2,s3,s4"),
        )
        store1.beginTransaction("req-partial", AgentPlaylistToolNames.CREATE_PLAYLIST, fp, "srv-1", "acc-1", playlistName = "Gym")
        store1.completeTransaction(
            requestId = "req-partial",
            mutationStatus = AgentPlaylistMutationStatus.PARTIAL,
            createdPlaylistId = "pl-gym",
            addedSongIds = listOf("s1"),
            skippedSongIds = listOf("s2"),
            failedSongIds = listOf("s3"),
            unverifiedSongIds = listOf("s4"),
        )

        val store2 = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 55_000L })
        val decision = store2.inspect("req-partial", fp)
        assertTrue(decision is LedgerTransactionDecision.PartialPreserved)
        val rec = (decision as LedgerTransactionDecision.PartialPreserved).record
        assertEquals("pl-gym", rec.createdPlaylistId)
        assertEquals(listOf("s1"), rec.addedSongIds)
        assertEquals(listOf("s2"), rec.skippedSongIds)
        assertEquals(listOf("s3"), rec.failedSongIds)
        assertEquals(listOf("s4"), rec.unverifiedSongIds)
    }

    @Test
    fun `ttl eviction removes records older than 15 minutes`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        var nowMs = 1_000_000L
        val store = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { nowMs })
        val fp = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.CREATE_PLAYLIST, "srv-1", "acc-1", mapOf("name" to "Old"),
        )
        store.beginTransaction("req-ttl", AgentPlaylistToolNames.CREATE_PLAYLIST, fp, "srv-1", "acc-1", playlistName = "Old")
        store.completeTransaction("req-ttl", AgentPlaylistMutationStatus.CREATED, createdPlaylistId = "pl-old")
        assertNotNull(store.findRecord("req-ttl"))

        nowMs += AgentMutationLedgerStore.DEFAULT_TTL_MS - 1L
        assertNotNull(store.findRecord("req-ttl"))

        nowMs += 1L
        assertNull(store.findRecord("req-ttl"))

        val reloaded = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { nowMs })
        assertNull(reloaded.findRecord("req-ttl"))
        assertTrue(reloaded.listRecords().isEmpty())
    }

    @Test
    fun `persisted ledger json contains zero secret fields and hashes accountRef`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        val rawAccountRef = "sensitive-user-email-or-uid-987654"
        val store = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 100_000L })
        val fp = AgentMutationLedgerStore.computeArgsFingerprint(
            AgentPlaylistToolNames.CREATE_PLAYLIST, "plugin:alpha", rawAccountRef, mapOf("name" to "Safe"),
        )
        store.beginTransaction("req-clean", AgentPlaylistToolNames.CREATE_PLAYLIST, fp, "plugin:alpha", rawAccountRef, playlistName = "Safe")
        store.completeTransaction("req-clean", AgentPlaylistMutationStatus.CREATED, createdPlaylistId = "pl-safe", addedSongIds = listOf("s1"))

        val rawJson = file.readText(Charsets.UTF_8)
        assertFalse("Raw accountRef must not appear on disk", rawJson.contains(rawAccountRef))
        assertFalse(rawJson.contains("cookie", ignoreCase = true))
        assertFalse(rawJson.contains("token", ignoreCase = true))
        assertFalse(rawJson.contains("userVariables", ignoreCase = true))
        assertFalse(rawJson.contains("sourcePayloadJson", ignoreCase = true))
        assertTrue(rawJson.contains("\"accountRefHash\""))
        assertTrue(rawJson.contains("\"argsFingerprint\""))
        assertTrue(rawJson.contains("\"createdPlaylistId\":\"pl-safe\""))
    }

    @Test
    fun `corrupt ledger file fails closed cleanly without throwing`() {
        val file = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        file.writeText("{not-valid-json", Charsets.UTF_8)
        val store = AgentMutationLedgerStore.createForTesting(file, wallClockMs = { 10_000L })
        assertTrue(store.listRecords().isEmpty())
    }
}
