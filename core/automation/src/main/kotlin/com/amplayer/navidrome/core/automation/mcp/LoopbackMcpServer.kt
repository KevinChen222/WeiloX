package com.amplayer.navidrome.core.automation.mcp

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Live runtime status of [LoopbackMcpServer] observed by the local Settings UI bridge card.
 */
data class LoopbackMcpServerState(
    val isRunning: Boolean = false,
    val port: Int? = null,
    val activeConnections: Int = 0,
)

/**
 * Zero-dependency pure JDK loopback MCP Streamable HTTP server.
 *
 * Binds strictly to [InetAddress.getLoopbackAddress] on an ephemeral port, caps concurrent
 * connections at [MAX_CONCURRENT_CONNECTIONS], starts only when an active session grants
 * [AdbAutomationScope.MCP_LOOPBACK], and tears down its listening socket and all active
 * client sockets immediately upon scope removal, expiry, or session revocation.
 */
@Singleton
class LoopbackMcpServer private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val rpcHandler: McpJsonRpcHandler,
    private val coroutineScope: CoroutineScope,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        rpcHandler: McpJsonRpcHandler,
    ) : this(
        sessionManager = sessionManager,
        rpcHandler = rpcHandler,
        coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    private val stateLock = Any()
    private val observing = AtomicBoolean(false)
    private val connectionSemaphore = Semaphore(MAX_CONCURRENT_CONNECTIONS, true)
    private val activeConnectionsCount = AtomicInteger(0)
    private val activeSockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var observerJob: Job? = null
    private var unsubscribeRevocation: (() -> Unit)? = null

    private val _serverState = MutableStateFlow(LoopbackMcpServerState())
    val serverState: StateFlow<LoopbackMcpServerState> = _serverState.asStateFlow()

    /**
     * Begins observing [AdbAutomationSessionManager.sessionState] and revocation callbacks so the
     * loopback server binds and shuts down strictly in lockstep with [AdbAutomationScope.MCP_LOOPBACK].
     */
    fun startObservingSession() {
        if (!observing.compareAndSet(false, true)) return
        unsubscribeRevocation = sessionManager.addRevocationListener {
            stopServer()
            reconcileSessionState(sessionManager.currentSnapshot())
        }
        reconcileSessionState(sessionManager.currentSnapshot())
        observerJob = coroutineScope.launch {
            sessionManager.sessionState.collect { snapshot ->
                reconcileSessionState(snapshot)
            }
        }
    }

    /**
     * Stops observing session updates and immediately closes any open listening and client sockets.
     */
    fun stopObservingAndShutdown() {
        observing.set(false)
        unsubscribeRevocation?.invoke()
        unsubscribeRevocation = null
        observerJob?.cancel()
        observerJob = null
        stopServer()
    }

    private fun reconcileSessionState(snapshot: AdbSessionSnapshot) {
        val shouldRun = snapshot.isActive && AdbAutomationScope.MCP_LOOPBACK in snapshot.grantedScopes
        if (shouldRun) {
            ensureStarted()
        } else {
            stopServer()
        }
    }

    private fun ensureStarted() {
        synchronized(stateLock) {
            if (serverSocket != null) return
            val boundSocket = try {
                // Bind explicitly to IPv4 loopback so Android localhost HTTP clients and adb forward connect reliably.
                ServerSocket(0, SERVER_SOCKET_BACKLOG, ipv4LoopbackAddress())
            } catch (_: IOException) {
                _serverState.value = LoopbackMcpServerState(isRunning = false, port = null, activeConnections = 0)
                return
            }
            serverSocket = boundSocket
            val localPort = boundSocket.localPort
            _serverState.value = LoopbackMcpServerState(
                isRunning = true,
                port = localPort,
                activeConnections = activeConnectionsCount.get(),
            )
            acceptJob = coroutineScope.launch(Dispatchers.IO) {
                runAcceptLoop(boundSocket)
            }
        }
    }

    private fun stopServer() {
        val jobToCancel: Job?
        synchronized(stateLock) {
            val socketToClose = serverSocket
            jobToCancel = acceptJob
            serverSocket = null
            acceptJob = null
            // Close listening socket inside stateLock so revocation/rebind callers never observe
            // isRunning=false before the OS kernel stops accepting connections on the old port.
            closeQuietly(socketToClose)
            _serverState.value = LoopbackMcpServerState(isRunning = false, port = null, activeConnections = 0)
        }
        jobToCancel?.cancel()
        val snapshotSockets = activeSockets.toList()
        activeSockets.clear()
        for (client in snapshotSockets) {
            closeQuietly(client)
        }
    }

    private suspend fun runAcceptLoop(listeningSocket: ServerSocket) {
        while (coroutineScope.isActive && !listeningSocket.isClosed) {
            val client = try {
                listeningSocket.accept()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                if (listeningSocket.isClosed) break
                continue
            }
            if (!isCurrentServerSocket(listeningSocket)) {
                closeQuietly(client)
                break
            }
            if (!connectionSemaphore.tryAcquire()) {
                coroutineScope.launch(Dispatchers.IO) {
                    rejectOverloadedConnection(client)
                }
                continue
            }
            activeSockets.add(client)
            val active = activeConnectionsCount.incrementAndGet()
            publishActiveConnectionsLocked(listeningSocket, active)
            coroutineScope.launch(Dispatchers.IO) {
                handleAcceptedConnection(listeningSocket, client)
            }
        }
    }

    private suspend fun handleAcceptedConnection(listeningSocket: ServerSocket, client: Socket) {
        try {
            client.soTimeout = LoopbackMcpHttpParser.SOCKET_READ_TIMEOUT_MS
            client.tcpNoDelay = true
            val parseResult = try {
                LoopbackMcpHttpParser.readRequest(client.getInputStream())
            } catch (_: SocketTimeoutException) {
                writeQuietly(
                    client,
                    LoopbackMcpHttpParser.jsonErrorResponse(
                        statusCode = 408,
                        reasonPhrase = "Request Timeout",
                        errorCode = "request_timeout",
                        message = "HTTP request read timed out",
                    ),
                )
                return
            } catch (_: IOException) {
                return
            }

            when (parseResult) {
                is McpHttpParseResult.EmptyEof -> return
                is McpHttpParseResult.Rejected -> {
                    writeQuietly(client, parseResult.response)
                    return
                }
                is McpHttpParseResult.Parsed -> {
                    val authError = LoopbackMcpHttpParser.validateBearerAuth(
                        headers = parseResult.request.headers,
                        verifyToken = sessionManager::verifyMcpBearerToken,
                    )
                    if (authError != null) {
                        writeQuietly(client, authError)
                        return
                    }
                    if (!isCurrentServerSocket(listeningSocket)) return
                    val rpcResponse = runSuspendCatching {
                        rpcHandler.handleRequest(parseResult.request.body)
                    }.getOrElse {
                        LoopbackMcpHttpParser.jsonErrorResponse(
                            statusCode = 500,
                            reasonPhrase = "Internal Server Error",
                            errorCode = "internal_error",
                            message = "MCP request processing failed",
                        )
                    }
                    writeQuietly(client, rpcResponse)
                }
            }
        } finally {
            activeSockets.remove(client)
            closeQuietly(client)
            val remaining = activeConnectionsCount.decrementAndGet().coerceAtLeast(0)
            connectionSemaphore.release()
            publishActiveConnectionsLocked(listeningSocket, remaining)
        }
    }

    private fun rejectOverloadedConnection(client: Socket) {
        try {
            client.soTimeout = OVERLOAD_TIMEOUT_MS
            val response = LoopbackMcpHttpParser.jsonErrorResponse(
                statusCode = 503,
                reasonPhrase = "Service Unavailable",
                errorCode = "server_busy",
                message = "Maximum concurrent MCP connections ($MAX_CONCURRENT_CONNECTIONS) reached",
                extraHeaders = mapOf("Retry-After" to "1"),
            )
            writeQuietly(client, response)
        } finally {
            closeQuietly(client)
        }
    }

    private fun isCurrentServerSocket(candidate: ServerSocket): Boolean = synchronized(stateLock) {
        serverSocket === candidate && !candidate.isClosed
    }

    private fun publishActiveConnectionsLocked(owner: ServerSocket, activeCount: Int) {
        synchronized(stateLock) {
            if (serverSocket === owner && !owner.isClosed) {
                _serverState.value = LoopbackMcpServerState(
                    isRunning = true,
                    port = owner.localPort,
                    activeConnections = activeCount,
                )
            }
        }
    }

    private fun writeQuietly(socket: Socket, response: McpHttpResponse) {
        try {
            LoopbackMcpHttpParser.writeResponse(socket.getOutputStream(), response)
            if (!socket.isClosed && !socket.isOutputShutdown) {
                socket.shutdownOutput()
            }
        } catch (_: IOException) {
            // Peer closed or server teardown interrupted write; nothing further to send.
        }
    }

    private fun closeQuietly(socket: ServerSocket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
            // Best-effort socket teardown.
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
            // Best-effort socket teardown.
        }
    }

    companion object {
        const val MAX_CONCURRENT_CONNECTIONS: Int = 4
        private const val SERVER_SOCKET_BACKLOG: Int = 8
        private const val OVERLOAD_TIMEOUT_MS: Int = 500

        private fun ipv4LoopbackAddress(): InetAddress =
            InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            rpcHandler: McpJsonRpcHandler,
            coroutineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ): LoopbackMcpServer = LoopbackMcpServer(
            sessionManager = sessionManager,
            rpcHandler = rpcHandler,
            coroutineScope = coroutineScope,
        )
    }
}
