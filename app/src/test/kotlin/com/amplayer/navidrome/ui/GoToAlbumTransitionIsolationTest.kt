package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.ui.navigation.BrowseBackStackLogic
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.IosNavTransitionState
import com.amplayer.navidrome.ui.navigation.NavStackEntry
import com.amplayer.navidrome.ui.navigation.NavTransitionMode
import com.amplayer.navidrome.ui.player.GoToCollapseStrategy
import com.amplayer.navidrome.ui.player.GoToPopoverMath
import com.amplayer.navidrome.ui.player.GoToTransitionGate
import com.amplayer.navidrome.ui.player.GoToTransitionPlan
import com.amplayer.navidrome.ui.player.buildFallbackAlbumSummary
import com.amplayer.navidrome.ui.player.executeGoToCollapseTransition
import com.amplayer.navidrome.ui.player.resolveGoToCollapseStrategy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoToAlbumTransitionIsolationTest {

    private val srv1 = ServerId("srv-1")
    private val srv2 = ServerId("srv-2")

    private fun album(
        id: String,
        serverId: ServerId = srv1,
        title: String = "Album $id",
        artist: String = "Artist $id",
        coverArtId: String? = "cov-$id",
        isStarred: Boolean = false,
    ): Album = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = artist,
        coverArtId = coverArtId,
        isStarred = isStarred,
    )

    private fun song(
        id: String,
        serverId: ServerId = srv1,
        albumId: String? = "alb-$id",
        albumTitle: String? = "Album $id",
        displayArtist: String = "Track Artist $id",
        displayAlbumArtist: String? = null,
        coverArtId: String? = "cov-$id",
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = albumId,
        albumTitle = albumTitle,
        displayArtist = displayArtist,
        displayAlbumArtist = displayAlbumArtist,
        artists = persistentListOf(ArtistRef("ar-$id", displayArtist)),
        coverArtId = coverArtId,
        year = 2024,
        genres = persistentListOf("Pop", "Synth"),
    )

    private fun albumDetail(id: String, serverId: ServerId = srv1): AlbumWithSongs {
        val summary = album(id = id, serverId = serverId)
        return AlbumWithSongs(
            album = summary,
            songs = persistentListOf(
                song(id = "$id-track-1", serverId = serverId, albumId = id, albumTitle = summary.title),
            ),
        )
    }

    @Test
    fun `RouteDetailStateCache isolates outgoing Album A while prewarming and loading Album B`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val cache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = 8)
            val keyA = DetailRouteKey(srv1, "alb-A")
            val keyB = DetailRouteKey(srv1, "alb-B")

            val detailA = albumDetail("alb-A")
            val detailB = albumDetail("alb-B")
            val upstreamA = MutableStateFlow<AlbumWithSongs?>(detailA)
            val upstreamB = MutableStateFlow<AlbumWithSongs?>(null)

            cache.seedSummary(keyA, detailA.album, overwrite = true)
            cache.putDetail(keyA, detailA) { it.album }

            val flowA = cache.observe(
                key = keyA,
                scope = scope,
                upstreamDetail = { upstreamA },
                extractSummary = { it.album },
            )
            val emissionsA = mutableListOf<RouteScopedDetailState<Album, AlbumWithSongs>>()
            val collectJob = scope.launch {
                flowA.collect { emissionsA.add(it) }
            }

            assertEquals("alb-A", flowA.value.summary?.id)
            assertEquals("alb-A", flowA.value.detail?.album?.id)
            assertFalse(flowA.value.isLoading)
            val baselineCountA = emissionsA.size

            // Phase 1 (t=0ms): Pre-warm Album B from Now Playing Song B while Album A is still visible
            val fallbackB = album(id = "alb-B", title = "Album B Fallback", coverArtId = "cov-B")
            cache.seedSummary(keyB, fallbackB, overwrite = false)
            cache.markLoading(keyB, generation = 1L)
            cache.putDetail(keyB, detailB) { it.album }
            cache.clearLoading(keyB, generation = 1L)

            // Album A MUST stay 100% frozen with zero extra emissions or mutations
            assertEquals(baselineCountA, emissionsA.size)
            assertEquals("alb-A", flowA.value.summary?.id)
            assertEquals("alb-A", flowA.value.detail?.album?.id)
            assertFalse(flowA.value.isLoading)

            // Phase 2 (t=250ms): Incoming Album B mounts and reads synchronous Frame-0 snapshot
            val flowB = cache.observe(
                key = keyB,
                scope = scope,
                upstreamDetail = { upstreamB },
                extractSummary = { it.album },
            )
            assertEquals("alb-B", flowB.value.summary?.id)
            assertEquals("alb-B", flowB.value.detail?.album?.id)
            assertEquals(1, flowB.value.detail?.songs?.size)
            assertFalse(flowB.value.isLoading)

            // Upstream Room update for Album B updates ONLY Album B
            val updatedB = detailB.copy(album = detailB.album.copy(isStarred = true))
            upstreamB.value = updatedB
            val observedB = withTimeout(1_000L) {
                flowB.first { it.detail?.album?.isStarred == true }
            }
            assertTrue(observedB.summary?.isStarred == true)
            assertFalse(flowA.value.summary?.isStarred == true)
            assertEquals(baselineCountA, emissionsA.size)

            collectJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `RouteDetailStateCache preserves existing summary when overwrite is false, guards stale loading gens, and clears on server switch`() {
        val cache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = 2)
        val keyA = DetailRouteKey(srv1, "alb-A")
        val keyB = DetailRouteKey(srv1, "alb-B")
        val keyC = DetailRouteKey(srv1, "alb-C")

        val richA = album(id = "alb-A", title = "Rich Album A", isStarred = true)
        val fallbackA = album(id = "alb-A", title = "Fallback Album A", isStarred = false)
        cache.seedSummary(keyA, richA, overwrite = true)
        cache.seedSummary(keyA, fallbackA, overwrite = false)
        assertEquals("Rich Album A", cache.snapshot(keyA) { it.album }.summary?.title)
        assertTrue(cache.snapshot(keyA) { it.album }.summary?.isStarred == true)

        // Newer loading generation cannot be cleared by stale generation
        cache.markLoading(keyA, generation = 1L)
        cache.markLoading(keyA, generation = 2L)
        cache.clearLoading(keyA, generation = 1L)
        assertTrue(cache.isLoading(keyA))
        cache.clearLoading(keyA, generation = 2L)
        assertFalse(cache.isLoading(keyA))

        // Optimistic favorite toggle on A does not touch B
        cache.putDetail(keyA, albumDetail("alb-A")) { it.album }
        cache.putDetail(keyB, albumDetail("alb-B")) { it.album }
        cache.updateSummaryIfPresent(keyA) { it.copy(isStarred = true) }
        cache.updateDetailIfPresent(keyA) { it.copy(album = it.album.copy(isStarred = true)) }
        assertTrue(cache.snapshot(keyA) { it.album }.detail?.album?.isStarred == true)
        assertFalse(cache.snapshot(keyB) { it.album }.detail?.album?.isStarred == true)

        // Bounded eviction (maxEntries = 2): adding C evicts eldest untouched key (keyB was touched before A's update)
        cache.putDetail(keyC, albumDetail("alb-C")) { it.album }
        assertTrue(cache.hasDetail(keyC))
        assertTrue(cache.hasDetail(keyA))
        assertFalse(cache.hasDetail(keyB))

        // Server switch clears all cached entries cleanly
        cache.clear()
        assertFalse(cache.hasDetail(keyA))
        assertFalse(cache.hasDetail(keyC))
        assertNull(cache.snapshot(keyA) { it.album }.summary)
    }

    @Test
    fun `buildFallbackAlbumSummary creates frame-0 Album from matching song and rejects mismatches`() {
        val current = song(
            id = "s-b1",
            serverId = srv1,
            albumId = "alb-B",
            albumTitle = "Velvet Sky",
            displayArtist = "Track Artist",
            displayAlbumArtist = "Album Artist",
            coverArtId = "cov-b",
        )

        val summary = buildFallbackAlbumSummary(current, srv1, "alb-B")
        assertNotNull(summary)
        assertEquals("alb-B", summary!!.id)
        assertEquals("Velvet Sky", summary.title)
        assertEquals("Album Artist", summary.displayArtist)
        assertEquals("cov-b", summary.coverArtId)
        assertEquals(2024, summary.year)

        // Falls back to displayArtist when displayAlbumArtist is null
        val noAlbumArtist = current.copy(displayAlbumArtist = null)
        assertEquals(
            "Track Artist",
            buildFallbackAlbumSummary(noAlbumArtist, srv1, "alb-B")?.displayArtist,
        )

        // Rejects wrong server, wrong album, blank title, or null song
        assertNull(buildFallbackAlbumSummary(current, srv2, "alb-B"))
        assertNull(buildFallbackAlbumSummary(current, srv1, "alb-A"))
        assertNull(buildFallbackAlbumSummary(current.copy(albumTitle = "  "), srv1, "alb-B"))
        assertNull(buildFallbackAlbumSummary(null, srv1, "alb-B"))
    }

    @Test
    fun `GoToPopoverMath computeTransitionPlan honors animator scales and slow-motion factor`() {
        val normal = GoToPopoverMath.computeTransitionPlan(
            motionDurationScale = 1f,
            systemAnimatorScale = 1f,
            slowMotionFactor = 1f,
        )
        assertFalse(normal.commitImmediately)
        assertEquals(GoToPopoverMath.ROUTE_PUSH_OVERLAP_DELAY_MS, normal.routePushDelayMs)

        val halfSpeed = GoToPopoverMath.computeTransitionPlan(
            motionDurationScale = 1f,
            systemAnimatorScale = 1f,
            slowMotionFactor = 0.5f,
        )
        assertFalse(halfSpeed.commitImmediately)
        assertEquals(500L, halfSpeed.routePushDelayMs)

        val noAnim = GoToPopoverMath.computeTransitionPlan(
            motionDurationScale = 1f,
            systemAnimatorScale = 0f,
            slowMotionFactor = 1f,
        )
        assertTrue(noAnim.commitImmediately)
        assertEquals(0L, noAnim.routePushDelayMs)

        val nanSlow = GoToPopoverMath.computeTransitionPlan(
            motionDurationScale = 1f,
            systemAnimatorScale = 1f,
            slowMotionFactor = Float.NaN,
        )
        assertEquals(GoToPopoverMath.ROUTE_PUSH_OVERLAP_DELAY_MS, nanSlow.routePushDelayMs)
    }

    @Test
    fun `GoToTransitionGate enforces prepare-before-commit, single-shot execution, superseding, and server-switch cancellation`() {
        val gate = GoToTransitionGate()
        val events = mutableListOf<String>()

        // 1. Normal two-phase sequence: prepare runs immediately, commit runs once after delay
        val token1 = gate.schedule(
            targetServerId = srv1,
            prepare = { events.add("prepare-B") },
            commit = { events.add("commit-B") },
        )
        assertEquals(listOf("prepare-B"), events)
        assertTrue(gate.hasPendingCommit)

        assertTrue(gate.commitIfPending(token = token1, activeServerId = srv1))
        assertEquals(listOf("prepare-B", "commit-B"), events)
        assertFalse(gate.hasPendingCommit)
        // Late unmount flush or duplicate call must be a no-op
        assertFalse(gate.commitIfPending(token = token1, activeServerId = srv1))
        assertFalse(gate.flushOnCollapseComplete(activeServerId = srv1))
        assertEquals(listOf("prepare-B", "commit-B"), events)

        // 2. Early collapse unmount flushes pending commit once; later timer is a no-op
        val token2 = gate.schedule(
            targetServerId = srv1,
            prepare = { events.add("prepare-C") },
            commit = { events.add("commit-C") },
        )
        assertTrue(gate.flushOnCollapseComplete(activeServerId = srv1))
        assertFalse(gate.commitIfPending(token = token2, activeServerId = srv1))
        assertEquals(listOf("prepare-B", "commit-B", "prepare-C", "commit-C"), events)

        // 3. Superseding a pending Go-To invalidates old token
        val staleToken = gate.schedule(
            targetServerId = srv1,
            prepare = { events.add("prepare-old") },
            commit = { events.add("commit-old") },
        )
        val freshToken = gate.schedule(
            targetServerId = srv1,
            prepare = { events.add("prepare-new") },
            commit = { events.add("commit-new") },
        )
        assertFalse(gate.commitIfPending(token = staleToken, activeServerId = srv1))
        assertTrue(gate.commitIfPending(token = freshToken, activeServerId = srv1))
        assertFalse("Stale commit must never run", "commit-old" in events)
        assertTrue("Fresh commit must run", "commit-new" in events)

        // 4. Server switch before commit drops navigation cleanly
        val crossServerToken = gate.schedule(
            targetServerId = srv1,
            prepare = { events.add("prepare-srv1") },
            commit = { events.add("commit-srv1") },
        )
        assertFalse(gate.commitIfPending(token = crossServerToken, activeServerId = srv2))
        assertFalse(gate.flushOnCollapseComplete(activeServerId = null))
        assertFalse("Cross-server commit must be dropped", "commit-srv1" in events)
    }

    @Test
    fun `cross-album GoTo A to B produces a single forward PUSH transition with isolated outgoing A and incoming B keys`() {
        val stack = mutableListOf(
            NavStackEntry(0L, BrowseRoute.TabRoot),
            NavStackEntry(1L, BrowseRoute.AlbumDetail(srv1, "alb-A")),
        )
        val initialEntry = stack.last()
        val navState = IosNavTransitionState(
            initialState = initialEntry,
            initialKey = "entry_${initialEntry.id}_${initialEntry.route}",
        )

        val outcome = BrowseBackStackLogic.push(
            backStack = stack,
            route = BrowseRoute.AlbumDetail(srv1, "alb-B"),
            nextEntryId = 2L,
        )
        assertTrue(outcome.changed)
        assertTrue(outcome.isForward)
        assertEquals(
            listOf(BrowseRoute.TabRoot, BrowseRoute.AlbumDetail(srv1, "alb-B")),
            stack.map { it.route },
        )

        val nextEntry = stack.last()
        val started = navState.onTargetChanged(
            nextState = nextEntry,
            nextKey = "entry_${nextEntry.id}_${nextEntry.route}",
            isRootSwitch = false,
            isForward = outcome.isForward,
            currentProgress = 1f,
        )
        assertTrue(started)
        assertEquals(NavTransitionMode.PUSH, navState.mode)
        assertEquals(BrowseRoute.AlbumDetail(srv1, "alb-A"), navState.outgoingState?.route)
        assertEquals(BrowseRoute.AlbumDetail(srv1, "alb-B"), navState.activeState.route)
        assertEquals(0f, navState.outgoingLayerZIndex(), 1e-4f)
        assertEquals(1f, navState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, navState.pendingStartProgress, 1e-4f)
    }

    @Test
    fun `resolveGoToCollapseStrategy picks commit-underneath when expanded opaque, immediate on reduceMotion, and fallback when partially open`() {
        assertEquals(
            GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE,
            resolveGoToCollapseStrategy(commitImmediately = true, expandProgress = 1f),
        )
        assertEquals(
            GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE,
            resolveGoToCollapseStrategy(commitImmediately = true, expandProgress = 0.2f),
        )
        assertEquals(
            GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE,
            resolveGoToCollapseStrategy(commitImmediately = false, expandProgress = 1f),
        )
        assertEquals(
            GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE,
            resolveGoToCollapseStrategy(commitImmediately = false, expandProgress = 0.95f),
        )
        assertEquals(
            GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE,
            resolveGoToCollapseStrategy(commitImmediately = false, expandProgress = 0.94f),
        )
        assertEquals(
            GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE,
            resolveGoToCollapseStrategy(commitImmediately = false, expandProgress = Float.NaN),
        )
    }

    @Test
    fun `executeGoToCollapseTransition commits destination underneath opaque expanded player and waits one frame before collapsing`() = runBlocking {
        val gate = GoToTransitionGate()
        val events = mutableListOf<String>()
        val frameGate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val job = executeGoToCollapseTransition(
                scope = scope,
                gate = gate,
                targetServerId = srv1,
                latestActiveServerId = { srv1 },
                expandProgress = { 1f },
                plan = GoToTransitionPlan(commitImmediately = false, routePushDelayMs = 250L),
                prepareDestination = { events.add("prepare") },
                commitDestination = { events.add("commit") },
                onCollapse = { events.add("collapse") },
                awaitMountedFrame = {
                    events.add("await-frame")
                    frameGate.await()
                },
                onBeforeAsyncCollapse = { events.add("prewarm") },
            )

            // Prepare + prewarm + commit all run BEFORE collapse so Layer 0 mounts the target album underneath.
            assertEquals(listOf("prepare", "prewarm", "commit", "await-frame"), events)
            assertFalse("Commit must already be consumed before collapse", gate.hasPendingCommit)
            assertNotNull(job)

            // Releasing the mounted frame triggers the single collapse handoff.
            frameGate.complete(Unit)
            job!!.join()
            assertEquals(listOf("prepare", "prewarm", "commit", "await-frame", "collapse"), events)
            // Late DisposableEffect.onDispose flush must be a no-op.
            assertFalse(gate.flushOnCollapseComplete(activeServerId = srv1))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `executeGoToCollapseTransition commits and collapses synchronously when commitImmediately is true`() {
        val gate = GoToTransitionGate()
        val events = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val job = executeGoToCollapseTransition(
                scope = scope,
                gate = gate,
                targetServerId = srv1,
                latestActiveServerId = { srv1 },
                expandProgress = { 1f },
                plan = GoToTransitionPlan(commitImmediately = true, routePushDelayMs = 0L),
                prepareDestination = { events.add("prepare") },
                commitDestination = { events.add("commit") },
                onCollapse = { events.add("collapse") },
            )
            assertNull(job)
            assertEquals(listOf("prepare", "commit", "collapse"), events)
            assertFalse(gate.hasPendingCommit)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `executeGoToCollapseTransition falls back to collapse-then-flush when sheet is partially collapsed`() {
        val gate = GoToTransitionGate()
        val events = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val job = executeGoToCollapseTransition(
                scope = scope,
                gate = gate,
                targetServerId = srv1,
                latestActiveServerId = { srv1 },
                expandProgress = { 0.4f },
                plan = GoToTransitionPlan(commitImmediately = false, routePushDelayMs = 250L),
                prepareDestination = { events.add("prepare") },
                commitDestination = { events.add("commit") },
                onCollapse = { events.add("collapse") },
            )
            assertNotNull(job)
            assertEquals(listOf("prepare", "collapse"), events)
            assertTrue(gate.hasPendingCommit)

            assertTrue(gate.flushOnCollapseComplete(activeServerId = srv1))
            assertEquals(listOf("prepare", "collapse", "commit"), events)
            job?.cancel()
        } finally {
            scope.cancel()
        }
    }
}
