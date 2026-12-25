package com.amplayer.navidrome.core.liquidglass.optics

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropHardwareProbeLifecycleTest {

    private class FakeHardwareProbe(val id: Int) {
        val events = mutableListOf<String>()
        var producerDestroyed: Int = 0
        var consumerClosed: Int = 0
        var operationsOnClosedConsumer: Int = 0

        fun renderAndRead() {
            if (consumerClosed > 0 || producerDestroyed > 0) {
                operationsOnClosedConsumer += 1
            }
        }
    }

    @Test
    fun `selectBackdropHardwareProbeBackend picks zero-ImageReader HardwareBufferRenderer on API 34+ and persistent ImageReader on API 33`() {
        assertEquals(BackdropHardwareProbeBackend.NONE, selectBackdropHardwareProbeBackend(29))
        assertEquals(BackdropHardwareProbeBackend.NONE, selectBackdropHardwareProbeBackend(32))
        assertEquals(BackdropHardwareProbeBackend.PERSISTENT_IMAGE_READER, selectBackdropHardwareProbeBackend(33))
        assertEquals(BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER, selectBackdropHardwareProbeBackend(34))
        assertEquals(BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER, selectBackdropHardwareProbeBackend(35))
        assertEquals(BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER, selectBackdropHardwareProbeBackend(36))
    }

    @Test
    fun `rapid sequential sample cycles reuse one persistent resource and tear down producer before consumer once`() {
        val created = mutableListOf<FakeHardwareProbe>()
        val drained = AtomicInteger(0)
        val lifecycle = BackdropHardwareProbeLifecycle(
            createResource = { FakeHardwareProbe(created.size + 1).also { created += it } },
            destroyProducer = { res ->
                res.producerDestroyed += 1
                res.events += "destroy_producer"
            },
            closeConsumer = { res ->
                res.consumerClosed += 1
                res.events += "close_consumer"
            },
            onAllDrainedAfterRelease = { drained.incrementAndGet() },
        )

        var firstProbe: FakeHardwareProbe? = null
        repeat(50) {
            val lease = lifecycle.tryAcquire()
            assertNotNull("Cycle $it must acquire persistent probe", lease)
            assertTrue(lifecycle.isLeaseActive(lease!!))
            if (firstProbe == null) firstProbe = lease.resource
            assertSame(firstProbe, lease.resource)
            lease.resource.renderAndRead()
            lease.complete()
            assertFalse(lifecycle.isInFlight())
        }

        assertEquals("Must allocate exactly one persistent probe across 50 tab/scroll samples", 1, created.size)
        assertEquals(0, firstProbe!!.operationsOnClosedConsumer)
        assertEquals(0, firstProbe!!.producerDestroyed)
        assertEquals(0, firstProbe!!.consumerClosed)
        assertEquals(0, drained.get())

        lifecycle.release()
        lifecycle.release()

        assertTrue(lifecycle.isReleased())
        assertFalse(lifecycle.hasResource())
        assertEquals(listOf("destroy_producer", "close_consumer"), firstProbe!!.events)
        assertEquals(1, firstProbe!!.producerDestroyed)
        assertEquals(1, firstProbe!!.consumerClosed)
        assertEquals(1, drained.get())
        assertNull(lifecycle.tryAcquire())
    }

    @Test
    fun `single-flight blocks concurrent overlapping capture during rapid tab switching`() {
        val created = mutableListOf<FakeHardwareProbe>()
        val lifecycle = BackdropHardwareProbeLifecycle(
            createResource = { FakeHardwareProbe(created.size + 1).also { created += it } },
            destroyProducer = { it.producerDestroyed += 1 },
            closeConsumer = { it.consumerClosed += 1 },
        )

        val lease1 = lifecycle.tryAcquire()
        assertNotNull(lease1)
        assertTrue(lifecycle.isInFlight())

        // Second capture while first async GPU render is still in flight returns null safely.
        assertNull(lifecycle.tryAcquire())
        assertEquals(1, created.size)

        lease1!!.complete()
        assertFalse(lifecycle.isInFlight())

        val lease2 = lifecycle.tryAcquire()
        assertNotNull(lease2)
        assertSame(lease1.resource, lease2!!.resource)
        lease2.complete()
        lifecycle.release()
    }

    @Test
    fun `release while render is in flight defers teardown until late callback completes and prevents abandoned consumer access`() {
        val created = mutableListOf<FakeHardwareProbe>()
        val drained = AtomicInteger(0)
        val lifecycle = BackdropHardwareProbeLifecycle(
            createResource = { FakeHardwareProbe(created.size + 1).also { created += it } },
            destroyProducer = { res ->
                res.producerDestroyed += 1
                res.events += "destroy_producer"
            },
            closeConsumer = { res ->
                res.consumerClosed += 1
                res.events += "close_consumer"
            },
            onAllDrainedAfterRelease = { drained.incrementAndGet() },
        )

        val inFlight = lifecycle.tryAcquire()!!
        lifecycle.release()

        // Must NOT tear down producer/consumer while RenderThread is still writing to the buffer.
        assertEquals(0, inFlight.resource.producerDestroyed)
        assertEquals(0, inFlight.resource.consumerClosed)
        assertEquals(0, drained.get())
        assertFalse("Late callback must see lease invalidated immediately on release", lifecycle.isLeaseActive(inFlight))
        assertNull("New captures must be rejected after release", lifecycle.tryAcquire())

        // Late RenderThread callback completes -> tears down producer strictly before consumer once.
        inFlight.complete()
        assertEquals(listOf("destroy_producer", "close_consumer"), inFlight.resource.events)
        assertEquals(1, inFlight.resource.producerDestroyed)
        assertEquals(1, inFlight.resource.consumerClosed)
        assertEquals(1, drained.get())

        // Duplicate complete() / release() calls must never double-close consumer.
        inFlight.complete()
        lifecycle.release()
        assertEquals(1, inFlight.resource.producerDestroyed)
        assertEquals(1, inFlight.resource.consumerClosed)
        assertEquals(1, drained.get())
    }

    @Test
    fun `producer destroy failure still closes consumer once without leaking buffer or ImageReader`() {
        val probe = FakeHardwareProbe(1)
        val drained = AtomicInteger(0)
        val lifecycle = BackdropHardwareProbeLifecycle(
            createResource = { probe },
            destroyProducer = { res ->
                res.producerDestroyed += 1
                res.events += "destroy_producer"
                throw IllegalStateException("simulated renderer error")
            },
            closeConsumer = { res ->
                res.consumerClosed += 1
                res.events += "close_consumer"
            },
            onAllDrainedAfterRelease = { drained.incrementAndGet() },
        )

        val lease = lifecycle.tryAcquire()!!
        lease.complete()
        lifecycle.release()

        assertEquals(listOf("destroy_producer", "close_consumer"), probe.events)
        assertEquals(1, probe.producerDestroyed)
        assertEquals(1, probe.consumerClosed)
        assertEquals(1, drained.get())
    }

    @Test
    fun `release racing with lazy resource creation tears down immediately without leaking`() {
        val created = mutableListOf<FakeHardwareProbe>()
        val drained = AtomicInteger(0)
        lateinit var lifecycle: BackdropHardwareProbeLifecycle<FakeHardwareProbe>
        lifecycle = BackdropHardwareProbeLifecycle(
            createResource = {
                val res = FakeHardwareProbe(created.size + 1).also { created += it }
                // Simulate composition disposing on another thread while createResource() runs.
                lifecycle.release()
                res
            },
            destroyProducer = { res ->
                res.producerDestroyed += 1
                res.events += "destroy_producer"
            },
            closeConsumer = { res ->
                res.consumerClosed += 1
                res.events += "close_consumer"
            },
            onAllDrainedAfterRelease = { drained.incrementAndGet() },
        )

        val lease = lifecycle.tryAcquire()
        assertNull("Acquire racing with release must return null", lease)
        assertEquals(1, created.size)
        assertEquals(listOf("destroy_producer", "close_consumer"), created[0].events)
        assertEquals(1, drained.get())
    }

    @Test
    fun `concurrent rapid create-sample-dispose cycles never access closed consumer or double-close`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            repeat(40) { cycle ->
                val created = CopyOnWriteArrayList<FakeHardwareProbe>()
                val drained = AtomicInteger(0)
                val lifecycle = BackdropHardwareProbeLifecycle(
                    createResource = { FakeHardwareProbe(cycle).also { created += it } },
                    destroyProducer = { res ->
                        res.producerDestroyed += 1
                        res.events += "destroy_producer"
                    },
                    closeConsumer = { res ->
                        res.consumerClosed += 1
                        res.events += "close_consumer"
                    },
                    onAllDrainedAfterRelease = { drained.incrementAndGet() },
                )

                val startLatch = CountDownLatch(1)
                val doneLatch = CountDownLatch(4)
                repeat(3) {
                    pool.execute {
                        try {
                            startLatch.await()
                            repeat(12) {
                                val lease = lifecycle.tryAcquire()
                                if (lease != null) {
                                    try {
                                        if (lifecycle.isLeaseActive(lease)) {
                                            lease.resource.renderAndRead()
                                        }
                                    } finally {
                                        lease.complete()
                                    }
                                }
                            }
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                }
                pool.execute {
                    try {
                        startLatch.await()
                        Thread.yield()
                        lifecycle.release()
                    } finally {
                        doneLatch.countDown()
                    }
                }
                startLatch.countDown()
                assertTrue(doneLatch.await(5, TimeUnit.SECONDS))
                lifecycle.release()

                assertEquals(1, drained.get())
                for (probe in created) {
                    assertEquals(0, probe.operationsOnClosedConsumer)
                    assertEquals(1, probe.producerDestroyed)
                    assertEquals(1, probe.consumerClosed)
                    assertEquals(listOf("destroy_producer", "close_consumer"), probe.events)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
