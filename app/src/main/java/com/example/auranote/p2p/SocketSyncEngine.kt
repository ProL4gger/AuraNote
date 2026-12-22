package com.example.auranote.p2p

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SocketSyncEngine(
    private val port: Int = SYNC_PORT
) {
    private data class ActiveMode(val isGroupOwner: Boolean, val hostAddress: String)

    private class ClientConnection(
        val id: String,
        val socket: Socket,
        val reader: BufferedReader,
        val writer: BufferedWriter,
        val writeMutex: Mutex = Mutex()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _linkState = MutableStateFlow<SocketLinkState>(SocketLinkState.Idle)
    val linkState: StateFlow<SocketLinkState> = _linkState.asStateFlow()

    private val _incomingLines = MutableSharedFlow<String>(extraBufferCapacity = 128)
    val incomingLines: Flow<String> = _incomingLines.asSharedFlow()

    private val _peerJoined = MutableSharedFlow<String?>(extraBufferCapacity = 16)
    val peerJoined: Flow<String?> = _peerJoined.asSharedFlow()

    private val clients = ConcurrentHashMap<String, ClientConnection>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var hostConnection: ClientConnection? = null

    @Volatile
    private var activeClientSocket: Socket? = null

    @Volatile
    private var activeMode: ActiveMode? = null

    @Volatile
    private var sessionGeneration: Long = 0L

    private var sessionJob: Job? = null
    private var closeJob: Job? = null

    @Synchronized
    fun start(isGroupOwner: Boolean, hostAddress: String) {
        val requested = ActiveMode(isGroupOwner, hostAddress)
        if (activeMode == requested && sessionJob?.isActive == true) {
            return
        }

        stop()

        if (!isGroupOwner && hostAddress.isBlank()) {
            _linkState.value = SocketLinkState.Error("Waiting for Group Owner IP address.")
            return
        }

        val pendingClose = closeJob
        val gen = ++sessionGeneration
        activeMode = requested
        sessionJob = scope.launch {
            pendingClose?.join()
            if (gen != sessionGeneration) return@launch
            if (isGroupOwner) {
                runHost(gen)
            } else {
                runClient(hostAddress, gen)
            }
        }
    }

    @Synchronized
    fun stop() {
        sessionGeneration++
        activeMode = null
        sessionJob?.cancel()
        sessionJob = null

        val serverToClose = serverSocket
        serverSocket = null

        val clientSocketToClose = activeClientSocket
        activeClientSocket = null

        val hostConnToClose = hostConnection
        hostConnection = null

        val clientConnsToClose = clients.values.toList()
        clients.clear()

        _linkState.value = SocketLinkState.Idle

        val previousClose = closeJob
        closeJob = scope.launch {
            previousClose?.join()
            runCatching { serverToClose?.close() }
            runCatching { clientSocketToClose?.close() }
            hostConnToClose?.let { closeQuietly(it) }
            clientConnsToClose.forEach { closeQuietly(it) }
        }
    }

    suspend fun sendToAll(line: String): Boolean {
        val serverPeer = hostConnection
        if (serverPeer != null) {
            return writeLine(serverPeer, line)
        }

        if (clients.isEmpty()) return false
        var sentAny = false
        for (client in clients.values) {
            if (writeLine(client, line)) {
                sentAny = true
            } else {
                removeClient(client.id)
            }
        }
        return sentAny
    }

    suspend fun sendToClient(clientId: String, line: String): Boolean {
        val target = clients[clientId] ?: return false
        val ok = writeLine(target, line)
        if (!ok) {
            removeClient(clientId)
        }
        return ok
    }

    private suspend fun runHost(gen: Long) {
        val server = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
        } catch (e: IOException) {
            if (gen == sessionGeneration) {
                _linkState.value = SocketLinkState.Error("Host port $port failed: ${e.message}")
            }
            return
        }

        if (gen != sessionGeneration) {
            runCatching { server.close() }
            return
        }

        serverSocket = server
        _linkState.value = SocketLinkState.WaitingForPeers

        try {
            while (scope.isActive && gen == sessionGeneration) {
                val accepted = server.accept()
                if (gen != sessionGeneration) {
                    runCatching { accepted.close() }
                    break
                }
                accepted.tcpNoDelay = true
                accepted.keepAlive = true
                val connection = createConnection(UUID.randomUUID().toString(), accepted)
                clients[connection.id] = connection
                _linkState.value = SocketLinkState.Live(
                    isHost = true,
                    connectedPeers = clients.size
                )
                _peerJoined.tryEmit(connection.id)

                scope.launch {
                    handleHostClient(connection, gen)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (gen == sessionGeneration) {
                _linkState.value = SocketLinkState.Error("Host socket stopped: ${e.message}")
            }
        } finally {
            runCatching { server.close() }
            if (serverSocket === server) {
                serverSocket = null
            }
        }
    }

    private suspend fun handleHostClient(connection: ClientConnection, gen: Long) {
        try {
            while (scope.isActive && gen == sessionGeneration) {
                val line = connection.reader.readLine() ?: break
                if (line.isBlank()) continue
                _incomingLines.tryEmit(line)
                relayToOtherClients(excludeId = connection.id, line = line)
            }
        } catch (_: IOException) {
            // Peer closed or lost link
        } finally {
            clients.remove(connection.id)
            closeQuietly(connection)
            if (gen == sessionGeneration) {
                _linkState.value = if (clients.isEmpty()) {
                    SocketLinkState.WaitingForPeers
                } else {
                    SocketLinkState.Live(isHost = true, connectedPeers = clients.size)
                }
            }
        }
    }

    private suspend fun relayToOtherClients(excludeId: String, line: String) {
        for (other in clients.values) {
            if (other.id == excludeId) continue
            if (!writeLine(other, line)) {
                removeClient(other.id)
            }
        }
    }

    private suspend fun runClient(hostAddress: String, gen: Long) {
        var attempt = 1
        while (scope.isActive && gen == sessionGeneration && attempt <= MAX_RECONNECT_ATTEMPTS) {
            _linkState.value = SocketLinkState.ConnectingToHost(attempt)
            val socket = Socket()
            if (gen != sessionGeneration) {
                runCatching { socket.close() }
                return
            }
            activeClientSocket = socket

            var connection: ClientConnection? = null
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(hostAddress, port), CONNECT_TIMEOUT_MS)
                if (gen != sessionGeneration) {
                    runCatching { socket.close() }
                    return
                }

                connection = createConnection(id = "host", socket = socket)
                hostConnection = connection
                attempt = 1
                _linkState.value = SocketLinkState.Live(isHost = false, connectedPeers = 1)
                _peerJoined.tryEmit(null)

                while (scope.isActive && gen == sessionGeneration) {
                    val line = connection.reader.readLine() ?: break
                    if (line.isBlank()) continue
                    _incomingLines.tryEmit(line)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // Retry below while Wi-Fi Direct group stays active
            } finally {
                if (hostConnection === connection) {
                    hostConnection = null
                }
                if (activeClientSocket === socket) {
                    activeClientSocket = null
                }
                if (connection != null) {
                    closeQuietly(connection)
                } else {
                    runCatching { socket.close() }
                }
            }

            if (gen != sessionGeneration || !scope.isActive) break
            val backoffMs = (500L * attempt).coerceAtMost(2_500L)
            attempt++
            delay(backoffMs)
        }

        if (gen == sessionGeneration && scope.isActive) {
            _linkState.value = SocketLinkState.Error("Could not reach host at $hostAddress:$port.")
        }
    }

    private fun createConnection(id: String, socket: Socket): ClientConnection = ClientConnection(
        id = id,
        socket = socket,
        reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8)),
        writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
    )

    private suspend fun writeLine(connection: ClientConnection, line: String): Boolean {
        return withContext(Dispatchers.IO) {
            connection.writeMutex.withLock {
                try {
                    connection.writer.write(line)
                    connection.writer.newLine()
                    connection.writer.flush()
                    true
                } catch (_: IOException) {
                    false
                }
            }
        }
    }

    private fun removeClient(clientId: String) {
        val removed = clients.remove(clientId) ?: return
        closeQuietly(removed)
        if (activeMode?.isGroupOwner == true) {
            _linkState.value = if (clients.isEmpty()) {
                SocketLinkState.WaitingForPeers
            } else {
                SocketLinkState.Live(isHost = true, connectedPeers = clients.size)
            }
        }
    }

    private fun closeQuietly(connection: ClientConnection) {
        runCatching { connection.socket.close() }
        runCatching { connection.reader.close() }
        runCatching { connection.writer.close() }
    }

    companion object {
        const val SYNC_PORT = 8988
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val MAX_RECONNECT_ATTEMPTS = 20
    }
}