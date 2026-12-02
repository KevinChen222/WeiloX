package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSessionCoordinatorTest {

    @Test
    fun `cold start initial attach preserves cold-restored playback queue and does not sever startup connections`() {
        var disconnectCount = 0
        var stopWatchingCount = 0
        var stopPlaybackCount = 0
        val playingServerId: ServerId? = null // Queue still restoring asynchronously on cold start
        val listenerEvents = mutableListOf<ServerId?>()

        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCount++ },
            stopLocalWatching = { stopWatchingCount++ },
            currentPlaybackServerId = { playingServerId },
            stopAndClearPlaybackQueue = { stopPlaybackCount++ },
        )
        coordinator.registerIsolationListener { nextId -> listenerEvents += nextId }

        val srvA = ServerId("srv-a")
        val epochA = coordinator.activateServerSession(
            nextServerId = srvA,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )

        assertTrue(coordinator.isSessionCurrent(epochA, srvA))
        assertTrue(coordinator.isActiveServer(srvA))
        assertEquals("Cold start must NOT wipe cold-restored queue", 0, stopPlaybackCount)
        assertEquals("Cold start must NOT disconnect startup HTTP connections", 0, disconnectCount)
        assertEquals("Cold start must NOT fire cross-server isolation listeners", emptyList<ServerId?>(), listenerEvents)
        assertEquals(1, stopWatchingCount) // non-local server ensures local watcher stopped
    }

    @Test
    fun `prepareSwitch atomically transitions server and prevents duplicate isolation on DataStore emit`() {
        var disconnectCount = 0
        var stopWatchingCount = 0
        var stopPlaybackCount = 0
        var sameServerResetCount = 0
        var playingServerId: ServerId? = ServerId("srv-a")
        val listenerEvents = mutableListOf<ServerId?>()

        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCount++ },
            stopLocalWatching = { stopWatchingCount++ },
            currentPlaybackServerId = { playingServerId },
            stopAndClearPlaybackQueue = {
                stopPlaybackCount++
                playingServerId = null
            },
        )
        coordinator.registerIsolationListener { nextId -> listenerEvents += nextId }

        val srvA = ServerId("srv-a")
        val srvB = ServerId("srv-b")

        // Initial cold attach to Server A (playingServerId already matches srvA)
        val epochA = coordinator.activateServerSession(
            nextServerId = srvA,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )
        assertTrue(coordinator.isSessionCurrent(epochA, srvA))
        assertEquals(0, stopPlaybackCount)
        assertEquals(0, disconnectCount)

        // Proactively prepare switch to Server B (e.g. ServerSessionViewModel.selectServer)
        val prepareEpoch = coordinator.prepareSwitch(srvB)
        assertTrue(prepareEpoch > epochA)
        assertFalse(coordinator.isSessionCurrent(epochA, srvA))
        assertTrue(coordinator.isActiveServer(srvB))
        assertEquals(1, stopPlaybackCount)
        assertNull(playingServerId)
        assertEquals(1, disconnectCount)
        assertEquals(listOf<ServerId?>(srvB), listenerEvents)

        // Repository emits Server B -> activateServerSession commits epochB WITHOUT a second
        // disconnectAllConnections() or second stopAndClearPlaybackQueue()!
        val epochB = coordinator.activateServerSession(
            nextServerId = srvB,
            isLocalFolder = false,
            onSameServerRefreshReset = { sameServerResetCount++ },
        )
        assertTrue(epochB > prepareEpoch)
        assertFalse(coordinator.isSessionCurrent(epochA, srvA))
        assertTrue(coordinator.isSessionCurrent(epochB, srvB))
        assertTrue(coordinator.isActiveServer(srvB))
        assertEquals(srvB, coordinator.currentServerId())
        assertEquals("Must NOT disconnect srvB's newly opened HTTP connections", 1, disconnectCount)
        assertEquals("Must NOT clear srvB's restoring queue when playingServerId is null", 1, stopPlaybackCount)
        assertEquals("Must NOT fire isolation listeners twice for the same switch", listOf<ServerId?>(srvB), listenerEvents)
        assertEquals(1, sameServerResetCount)
    }

    @Test
    fun `implicit cross-server switch without prepareSwitch isolates previous server cleanly`() {
        var disconnectCount = 0
        var stopPlaybackCount = 0
        var playingServerId: ServerId? = ServerId("srv-a")
        val listenerEvents = mutableListOf<ServerId?>()

        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCount++ },
            stopLocalWatching = {},
            currentPlaybackServerId = { playingServerId },
            stopAndClearPlaybackQueue = {
                stopPlaybackCount++
                playingServerId = null
            },
        )
        coordinator.registerIsolationListener { nextId -> listenerEvents += nextId }

        val srvA = ServerId("srv-a")
        val srvC = ServerId("srv-c")

        val epochA = coordinator.activateServerSession(srvA, isLocalFolder = false, onSameServerRefreshReset = {})
        assertTrue(coordinator.isSessionCurrent(epochA, srvA))

        // New server saved via submitServerDraft -> directly emits srvC without prepareSwitch
        val epochC = coordinator.activateServerSession(srvC, isLocalFolder = false, onSameServerRefreshReset = {})
        assertFalse(coordinator.isSessionCurrent(epochA, srvA))
        assertTrue(coordinator.isSessionCurrent(epochC, srvC))
        assertEquals(1, stopPlaybackCount)
        assertEquals(1, disconnectCount)
        assertEquals(listOf<ServerId?>(srvC), listenerEvents)
    }

    @Test
    fun `same-server refresh advances epoch without stopping playback or firing cross-server isolation`() {
        var disconnectCount = 0
        var stopWatchingCount = 0
        var stopPlaybackCount = 0
        var isolationCount = 0
        var sameServerResetCount = 0
        val srvLocal = ServerId("local-1")

        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCount++ },
            stopLocalWatching = { stopWatchingCount++ },
            currentPlaybackServerId = { srvLocal },
            stopAndClearPlaybackQueue = { stopPlaybackCount++ },
        )
        coordinator.registerIsolationListener { isolationCount++ }

        val epoch1 = coordinator.activateServerSession(
            nextServerId = srvLocal,
            isLocalFolder = true,
            onSameServerRefreshReset = { sameServerResetCount++ },
        )
        assertEquals(0, isolationCount)
        assertEquals(0, sameServerResetCount)
        assertEquals(0, disconnectCount)
        assertEquals(0, stopWatchingCount)

        // Updating local folder manifest on the SAME serverId
        val epoch2 = coordinator.activateServerSession(
            nextServerId = srvLocal,
            isLocalFolder = true,
            onSameServerRefreshReset = { sameServerResetCount++ },
        )
        assertTrue(epoch2 > epoch1)
        assertFalse(coordinator.isSessionCurrent(epoch1, srvLocal))
        assertTrue(coordinator.isSessionCurrent(epoch2, srvLocal))
        assertEquals(1, sameServerResetCount)
        assertEquals(0, isolationCount)
        assertEquals(0, disconnectCount)
        assertEquals(0, stopPlaybackCount)
        assertEquals(0, stopWatchingCount)

        // Switching same serverId to non-local stops local watching without full isolation
        val epoch3 = coordinator.activateServerSession(
            nextServerId = srvLocal,
            isLocalFolder = false,
            onSameServerRefreshReset = { sameServerResetCount++ },
        )
        assertTrue(epoch3 > epoch2)
        assertEquals(2, sameServerResetCount)
        assertEquals(1, stopWatchingCount)
        assertEquals(0, isolationCount)
    }

    @Test
    fun `editing active connection settings invalidates outstanding requests and preserves playback`() {
        val srvA = ServerId("srv-a")
        val srvB = ServerId("srv-b")
        val events = mutableListOf<ServerId?>()
        var disconnects = 0
        var stops = 0
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnects++ },
            stopLocalWatching = {},
            currentPlaybackServerId = { srvA },
            stopAndClearPlaybackQueue = { stops++ },
        )
        coordinator.registerIsolationListener { events += it }
        val originalEpoch = coordinator.activateServerSession(srvA, isLocalFolder = false) {}

        coordinator.invalidateEditedServer(srvB)
        assertTrue(coordinator.isSessionCurrent(originalEpoch, srvA))
        assertEquals(0, disconnects)

        coordinator.invalidateEditedServer(srvA)
        assertFalse(coordinator.isSessionCurrent(originalEpoch, srvA))
        assertTrue(coordinator.isSessionCurrent(coordinator.currentEpoch(), srvA))
        assertEquals(listOf(srvA), events)
        assertEquals(1, disconnects)
        assertEquals(0, stops)
    }

    @Test
    fun `sign-out and active server deletion isolate playback and unregister removes listener cleanly`() {
        var stopPlaybackCount = 0
        var disconnectCount = 0
        var listenerCalls = 0
        val srvA = ServerId("srv-a")
        val srvB = ServerId("srv-b")
        var playingServerId: ServerId? = srvA

        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCount++ },
            stopLocalWatching = {},
            currentPlaybackServerId = { playingServerId },
            stopAndClearPlaybackQueue = {
                stopPlaybackCount++
                playingServerId = null
            },
        )
        val unregister = coordinator.registerIsolationListener { listenerCalls++ }

        val epochA = coordinator.activateServerSession(
            nextServerId = srvA,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )
        assertEquals(0, listenerCalls)
        assertEquals(0, stopPlaybackCount)

        // Delete active server -> prepareSwitch(null) isolates srvA immediately
        coordinator.prepareSwitch(null)
        assertFalse(coordinator.isSessionCurrent(epochA, srvA))
        assertNull(coordinator.currentServerId())
        assertEquals(1, stopPlaybackCount)
        assertEquals(1, disconnectCount)
        assertEquals(1, listenerCalls)

        // Fallback to remaining srvB after delete -> attaches cleanly without double disconnect
        val epochB = coordinator.activateServerSession(
            nextServerId = srvB,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )
        assertTrue(coordinator.isSessionCurrent(epochB, srvB))
        assertEquals(1, disconnectCount)
        assertEquals(1, stopPlaybackCount)

        unregister()
        coordinator.prepareSwitch(null)
        assertNull(coordinator.currentServerId())
        assertEquals(1, listenerCalls) // unregistered listener was not invoked again
    }
}
