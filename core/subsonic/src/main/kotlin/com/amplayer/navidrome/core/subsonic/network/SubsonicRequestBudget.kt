package com.amplayer.navidrome.core.subsonic.network

import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Overrides path classification where the same URL can serve playback and an offline download. */
enum class SubsonicTraffic {
    PLAYBACK,
    DOWNLOAD,
    /** A resumable catalog request that yields to user-visible work. */
    BACKGROUND,
    /** User-visible metadata or search work. */
    INTERACTIVE,
}

/** Asynchronous calls enqueue with the shared budget before entering the OkHttp dispatcher. */
fun OkHttpClient.newSubsonicCall(request: Request): Call =
    subsonicBudget()?.newCall(this, request) ?: newCall(request)

internal fun OkHttpClient.cancelQueuedSubsonicCalls() = subsonicBudget()?.cancelQueued()

internal fun OkHttpClient.shareSubsonicRouteBudget(primary: String, fallbacks: List<String>) {
    if (fallbacks.isEmpty()) return
    val main = primary.toHttpUrlOrNull() ?: return
    subsonicBudget()?.linkRoutes(main, fallbacks.mapNotNull { it.toHttpUrlOrNull() })
}

internal fun OkHttpClient.shareSubsonicRouteBudget(urls: Collection<String>) {
    val parsed = urls.mapNotNull { it.trim().toHttpUrlOrNull() }
    if (parsed.size < 2) return
    subsonicBudget()?.linkRoutes(parsed.first(), parsed.drop(1))
}

private fun OkHttpClient.subsonicBudget(): SubsonicRequestBudget? =
    interceptors.firstNotNullOfOrNull { it as? SubsonicRequestBudget }

/** Shared by the regular and streaming clients, including synchronous calls. */
internal class SubsonicRequestBudget : Interceptor {
    private data class Authority(val host: String, val port: Int)

    private enum class State { NEW, WAITING, ACTIVE, DONE }

    private class Slot(request: Request) {
        var authority = Authority(request.url.host, request.url.port)
        private val traffic = request.tag(SubsonicTraffic::class.java) ?: request.url.pathSegments.let { segments ->
            if (segments.getOrNull(segments.lastIndex - 1) == "rest" &&
                segments.last().removeSuffix(".view") == "stream"
            ) {
                SubsonicTraffic.PLAYBACK
            } else {
                SubsonicTraffic.BACKGROUND
            }
        }
        val playback = traffic == SubsonicTraffic.PLAYBACK
        val interactive = traffic == SubsonicTraffic.INTERACTIVE
        val background = traffic == SubsonicTraffic.BACKGROUND || traffic == SubsonicTraffic.DOWNLOAD
        var state = State.NEW
        var cancelQueued: (() -> Unit)? = null
    }

    private class ServerBudget {
        val waiting = LinkedHashMap<Slot, () -> Unit>()
        var active = 0
        var background = 0
        var draining = false
    }

    private val lock = Any()
    private val servers = mutableMapOf<Authority, ServerBudget>()

    // Remember aliases for the process lifetime so an old in-flight call continues to count
    // when settings are refreshed.
    private val routes = mutableMapOf<Authority, Authority>()

    fun linkRoutes(main: okhttp3.HttpUrl, alternates: List<okhttp3.HttpUrl>) = synchronized(lock) {
        val first = Authority(main.host, main.port)
        val target = routes[first] ?: first
        for (alternate in alternates) {
            val second = Authority(alternate.host, alternate.port)
            val old = routes[second] ?: second
            if (old == target) continue
            routes.entries.forEach { if (it.value == old) it.setValue(target) }
            routes[second] = target
            routes[old] = target
            servers.remove(old)?.let { source ->
                val dest = servers.getOrPut(target, ::ServerBudget)
                dest.active += source.active
                dest.background += source.background
                dest.waiting.putAll(source.waiting)
                // Separately admitted calls cannot be taken back. When the new topology would
                // exceed either cap, park both groups' queues until the old leases drain.
                dest.draining = dest.draining || source.draining ||
                    dest.active > MAX_REQUESTS || dest.background > MAX_BACKGROUND_REQUESTS
            }
        }
    }

    fun newCall(client: OkHttpClient, request: Request): Call = BudgetedCall(client, request, Slot(request))

    fun cancelQueued() {
        val canceled = synchronized(lock) {
            buildList {
                for (server in servers.values) {
                    val iterator = server.waiting.keys.iterator()
                    while (iterator.hasNext()) {
                        val slot = iterator.next()
                        val cancel = slot.cancelQueued ?: continue
                        iterator.remove()
                        slot.state = State.DONE
                        slot.cancelQueued = null
                        add(cancel)
                    }
                }
            }
        }
        canceled.forEach { it() }
    }

    private inner class BudgetedCall(
        private val client: OkHttpClient,
        private val original: Request,
        private val slot: Slot,
        private val delegate: Call = client.newCall(original.newBuilder().tag(Slot::class.java, slot).build()),
    ) : Call by delegate {
        private val executed = AtomicBoolean(false)
        private val dispatched = AtomicBoolean(false)
        private val playbackResponse = AtomicReference<Response?>()
        @Volatile private var pendingCallback: Callback? = null

        override fun request() = original
        override fun clone(): Call = newCall(client, original)
        override fun isExecuted() = executed.get()

        override fun execute(): Response {
            check(executed.compareAndSet(false, true)) { "Already Executed" }
            return delegate.execute()
        }

        override fun enqueue(responseCallback: Callback) {
            check(executed.compareAndSet(false, true)) { "Already Executed" }
            pendingCallback = responseCallback
            if (delegate.isCanceled()) cancelPending()
            submit(slot, cancelQueued = ::cancel) {
                if (dispatched.compareAndSet(false, true)) {
                    pendingCallback = null
                    delegate.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            release(slot)
                            responseCallback.onFailure(this@BudgetedCall, e)
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (slot.playback) {
                                // Media3 can abandon its response future if open() is interrupted at handoff.
                                playbackResponse.set(response)
                                if (delegate.isCanceled()) {
                                    closePlaybackResponse()
                                    responseCallback.onFailure(this@BudgetedCall, IOException("Canceled"))
                                    return
                                }
                            }
                            try {
                                responseCallback.onResponse(this@BudgetedCall, response)
                            } catch (error: Throwable) {
                                response.close()
                                throw error
                            }
                        }
                    })
                }
            }
        }

        override fun cancel() {
            delegate.cancel()
            closePlaybackResponse()
            cancelPending()
        }

        private fun closePlaybackResponse() {
            runCatching { playbackResponse.getAndSet(null)?.close() }
        }

        private fun cancelPending() {
            val callback = pendingCallback ?: return
            if (dispatched.compareAndSet(false, true)) {
                pendingCallback = null
                release(slot)
                callback.onFailure(this, IOException("Canceled"))
            }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val slot = request.tag(Slot::class.java) ?: Slot(request)
        return try {
            if (synchronized(lock) { slot.state != State.ACTIVE }) awaitSlot(slot, chain.call())
            val response = chain.proceed(request.newBuilder().tag(Slot::class.java, slot).build())
            try {
                response.newBuilder().body(PermittedBody(response.body) { release(slot) }).build()
            } catch (error: Throwable) {
                response.close()
                throw error
            }
        } catch (error: Throwable) {
            release(slot)
            throw error
        }
    }

    /** OkHttp follows redirects below application interceptors. Move the lease before sending
     * request bytes to another origin, releasing the old origin before waiting at the new one. */
    val followupBudget = Interceptor { chain ->
        val request = chain.request()
        val slot = request.tag(Slot::class.java)
        val target = Authority(request.url.host, request.url.port)
        if (slot != null && slot.authority != target) {
            release(slot)
            synchronized(lock) {
                slot.authority = target
                slot.state = State.NEW
            }
            awaitSlot(slot, chain.call())
        }
        chain.proceed(request)
    }

    private fun awaitSlot(slot: Slot, call: Call) {
        val admitted = CountDownLatch(1)
        submit(slot, start = admitted::countDown)
        try {
            while (!call.isCanceled()) {
                if (admitted.await(50, TimeUnit.MILLISECONDS)) {
                    if (!call.isCanceled()) return
                    break
                }
            }
            throw IOException("Canceled")
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while awaiting a Subsonic request slot").apply { initCause(interrupted) }
        }
    }

    private fun submit(slot: Slot, cancelQueued: (() -> Unit)? = null, start: () -> Unit) {
        val ready = synchronized(lock) {
            if (slot.state != State.NEW) return
            slot.state = State.WAITING
            slot.cancelQueued = cancelQueued
            val server = servers.getOrPut(routes[slot.authority] ?: slot.authority, ::ServerBudget)
            server.waiting[slot] = start
            promote(server)
        }
        ready.forEach { it() }
    }

    private fun release(slot: Slot) {
        val ready = synchronized(lock) {
            val owner = routes[slot.authority] ?: slot.authority
            val server = servers[owner]
            when (slot.state) {
                State.DONE -> return
                State.ACTIVE -> {
                    checkNotNull(server).active--
                    if (!slot.playback) server.background--
                }
                State.WAITING -> checkNotNull(server).waiting.remove(slot)
                State.NEW -> Unit
            }
            slot.state = State.DONE
            slot.cancelQueued = null
            if (server == null) return
            if (server.active == 0 && server.waiting.isEmpty()) servers.remove(owner)
            promote(server)
        }
        ready.forEach { it() }
    }

    private fun promote(server: ServerBudget): List<() -> Unit> = buildList {
        if (server.draining) {
            if (server.active != 0) return@buildList
            server.draining = false
        }
        // Priority order: PLAYBACK > INTERACTIVE > BACKGROUND/DOWNLOAD (FIFO within each tier).
        // Non-playback work is capped at three active requests so one slot always remains
        // reserved for audio streaming playback.
        while (server.active < MAX_REQUESTS) {
            val candidate = server.waiting.entries.firstOrNull { it.key.playback }
                ?: if (server.background < MAX_BACKGROUND_REQUESTS) {
                    server.waiting.entries.firstOrNull { it.key.interactive }
                        ?: server.waiting.entries.firstOrNull { !it.key.playback }
                } else {
                    null
                }
                ?: break
            server.waiting.remove(candidate.key)
            val slot = candidate.key
            slot.state = State.ACTIVE
            slot.cancelQueued = null
            server.active++
            if (!slot.playback) server.background++
            add(candidate.value)
        }
    }

    private class PermittedBody(private val body: ResponseBody, release: () -> Unit) : ResponseBody() {
        private val permittedSource = object : ForwardingSource(body.source()) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    release()
                }
            }
        }.buffer()

        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun source() = permittedSource
    }

    private companion object {
        const val MAX_REQUESTS = 4
        const val MAX_BACKGROUND_REQUESTS = MAX_REQUESTS - 1
    }
}
