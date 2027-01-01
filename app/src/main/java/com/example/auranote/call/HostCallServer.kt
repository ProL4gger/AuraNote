package com.example.auranote.call

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Host-side (Wi-Fi Direct Group Owner) voice conference bridge.
 *
 * Clients keep one TCP control/media connection to this server. The host mixes all active
 * participant microphones in 20 ms PCM16 frames and sends each client a personal mix that
 * excludes that client's own microphone, so nobody hears themselves echoed back.
 */
internal class HostCallServer(
    private val scope: CoroutineScope,
    private val port: Int,
    private val localDeviceId: String,
    private val localName: () -> String,
    private val onSnapshot: (Snapshot) -> Unit,
    private val onHostMix: (ByteArray) -> Unit,
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit
) {
    data class ClientInfo(
        val deviceId: String,
        val displayName: String,
        val joined: Boolean,
        val muted: Boolean
    )

    data class Snapshot(
        val callActive: Boolean,
        val hostJoined: Boolean,
        val hostMuted: Boolean,
        val clients: List<ClientInfo>
    )

    private data class OutboundPacket(
        val type: Int,
        val payload: ByteArray
    )

    private class HostClient(
        val deviceId: String,
        val displayName: String,
        val socket: Socket,
        val input: DataInputStream,
        val output: DataOutputStream
    ) {
        var joined: Boolean = false
        var muted: Boolean = false
        val uplink = PcmJitterBuffer(4)
        val controlChannel = Channel<OutboundPacket>(Channel.UNLIMITED)
        val audioChannel = Channel<OutboundPacket>(
            capacity = 6,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        val writeMutex = Mutex()

        @Volatile
        var writerJobs: List<Job> = emptyList()
    }

    private val lock = Any()
    private val clients = LinkedHashMap<String, HostClient>()
    private val hostMic = PcmJitterBuffer(4)

    private var stopped = false
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var callActive = false
    private var hostJoined = false
    private var hostMuted = false

    private var mixerExecutor: ScheduledExecutorService? = null
    private var mixerFuture: ScheduledFuture<*>? = null

    fun start() {
        synchronized(lock) {
            if (acceptJob != null || stopped) return
            callActive = false
            hostJoined = false
            hostMuted = false
            hostMic.clear()
            val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "AuraNoteCallMixer").apply { isDaemon = true }
            }
            mixerExecutor = executor
            mixerFuture = executor.scheduleAtFixedRate(
                { mixTick() },
                20L,
                20L,
                TimeUnit.MILLISECONDS
            )
        }
        acceptJob = scope.launch(Dispatchers.IO) { acceptLoop() }
    }

    fun stop() {
        val clientsToClose: List<HostClient>
        val executor: ScheduledExecutorService?
        synchronized(lock) {
            if (stopped) return
            stopped = true
            callActive = false
            hostJoined = false
            hostMuted = false
            hostMic.clear()
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptJob?.cancel()
            acceptJob = null
            mixerFuture?.cancel(false)
            mixerFuture = null
            executor = mixerExecutor
            mixerExecutor = null
            clientsToClose = clients.values.toList()
            clients.clear()
        }
        clientsToClose.forEach { closeClient(it) }
        runCatching { executor?.shutdownNow() }
    }

    fun startOrJoinFromHost() {
        synchronized(lock) {
            if (stopped) return
            if (!callActive) {
                callActive = true
                hostJoined = true
                hostMuted = false
                hostMic.clear()
            } else if (!hostJoined) {
                hostJoined = true
                hostMuted = false
                hostMic.clear()
            }
        }
        broadcastState()
    }

    fun leaveHost() {
        synchronized(lock) {
            if (stopped) return
            hostJoined = false
            hostMuted = false
            hostMic.clear()
            endCallIfEmptyLocked()
        }
        broadcastState()
    }

    fun endCallForAll() {
        synchronized(lock) {
            if (stopped) return
            callActive = false
            hostJoined = false
            hostMuted = false
            hostMic.clear()
            clients.values.forEach { client ->
                client.joined = false
                client.muted = false
                client.uplink.clear()
            }
        }
        broadcastState()
    }

    fun setHostMuted(muted: Boolean) {
        synchronized(lock) {
            if (stopped) return
            hostMuted = muted
            if (muted) hostMic.clear()
        }
        broadcastState()
    }

    fun submitHostMic(frame: ByteArray) {
        if (frame.size != CALL_FRAME_BYTES) return
        synchronized(lock) {
            if (!stopped && callActive && hostJoined && !hostMuted) {
                hostMic.offer(frame)
            }
        }
    }

    fun setClientMuted(clientId: String, muted: Boolean) {
        synchronized(lock) {
            if (stopped) return
            val client = clients[clientId] ?: return
            if (client.muted == muted) return
            client.muted = muted
            if (muted) client.uplink.clear()
        }
        broadcastState()
    }

    private suspend fun acceptLoop() {
        var server: ServerSocket? = null
        var lastError: IOException? = null
        for (attempt in 1..BIND_ATTEMPTS) {
            if (stopped) return
            val candidate = ServerSocket()
            try {
                candidate.reuseAddress = true
                candidate.bind(InetSocketAddress(port))
                server = candidate
                break
            } catch (error: IOException) {
                lastError = error
                runCatching { candidate.close() }
                if (attempt < BIND_ATTEMPTS) {
                    delay(BIND_RETRY_MS)
                }
            }
        }
        val bound = server
        if (bound == null) {
            if (!stopped) {
                onError("Voice server failed: ${lastError?.message ?: "port $port unavailable"}")
            }
            return
        }

        try {
            synchronized(lock) {
                if (stopped) {
                    runCatching { bound.close() }
                    return
                }
                serverSocket = bound
            }
            onReady()
            while (currentCoroutineContext().isActive) {
                val socket = bound.accept()
                if (stopped) {
                    runCatching { socket.close() }
                    break
                }
                scope.launch(Dispatchers.IO) { handleSocket(socket) }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: IOException) {
            if (!stopped) {
                onError("Voice server failed: ${error.message ?: "port $port unavailable"}")
            }
        } finally {
            runCatching { bound.close() }
            synchronized(lock) {
                if (serverSocket === bound) {
                    serverSocket = null
                }
            }
        }
    }

    private suspend fun handleSocket(socket: Socket) {
        var client: HostClient? = null
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

            val first = readCallPacket(input)
            if (first == null || first.type != PACKET_CONTROL) return
            val hello = decodeCallControl(first.payload) as? CallControl.Hello ?: return
            if (hello.deviceId == localDeviceId || hello.deviceId.isBlank()) return
            socket.soTimeout = 0

            val newClient = HostClient(
                deviceId = hello.deviceId,
                displayName = hello.displayName.ifBlank { "Unknown device" },
                socket = socket,
                input = input,
                output = output
            )
            val controlJob = scope.launch(Dispatchers.IO) {
                writerLoop(newClient, newClient.controlChannel)
            }
            val audioJob = scope.launch(Dispatchers.IO) {
                writerLoop(newClient, newClient.audioChannel)
            }
            newClient.writerJobs = listOf(controlJob, audioJob)

            val replaced = synchronized(lock) {
                if (stopped) {
                    closeClient(newClient)
                    return
                }
                clients.put(newClient.deviceId, newClient)
            }
            replaced?.let { closeClient(it) }
            client = newClient
            broadcastState()

            while (currentCoroutineContext().isActive) {
                val packet = readCallPacket(input) ?: break
                when (packet.type) {
                    PACKET_CONTROL -> {
                        val control = decodeCallControl(packet.payload) ?: continue
                        handleControl(newClient, control)
                    }

                    PACKET_MIC -> handleClientMic(newClient, packet.payload)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IOException) {
            // Peer disconnected or socket closed during teardown.
        } catch (_: Throwable) {
            // Malformed peer traffic is isolated to this connection.
        } finally {
            val current = client
            if (current != null) {
                val wasRegistered = synchronized(lock) {
                    if (clients[current.deviceId] === current) {
                        clients.remove(current.deviceId)
                        endCallIfEmptyLocked()
                        true
                    } else {
                        false
                    }
                }
                closeClient(current)
                if (wasRegistered) {
                    broadcastState()
                }
            } else {
                runCatching { socket.close() }
            }
        }
    }

    private suspend fun writerLoop(
        client: HostClient,
        channel: Channel<OutboundPacket>
    ) {
        try {
            for (packet in channel) {
                client.writeMutex.withLock {
                    writeCallPacket(client.output, packet.type, packet.payload)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IOException) {
            runCatching { client.socket.close() }
        }
    }

    private fun handleControl(client: HostClient, control: CallControl) {
        when (control) {
            is CallControl.Hello -> Unit

            CallControl.StartCall -> {
                synchronized(lock) {
                    if (!stopped && !callActive) {
                        callActive = true
                        hostMuted = false
                        hostMic.clear()
                    }
                }
                broadcastState()
            }

            is CallControl.SetJoined -> {
                synchronized(lock) {
                    if (stopped) return@synchronized
                    if (control.joined) {
                        callActive = true
                        client.joined = true
                        client.muted = false
                        client.uplink.clear()
                    } else {
                        client.joined = false
                        client.muted = false
                        client.uplink.clear()
                        endCallIfEmptyLocked()
                    }
                }
                broadcastState()
            }

            is CallControl.SetMuted -> {
                synchronized(lock) {
                    if (stopped) return@synchronized
                    client.muted = control.muted
                    if (control.muted) client.uplink.clear()
                }
                broadcastState()
            }

            CallControl.LeaveCall -> {
                synchronized(lock) {
                    if (stopped) return@synchronized
                    client.joined = false
                    client.muted = false
                    client.uplink.clear()
                    endCallIfEmptyLocked()
                }
                broadcastState()
            }

            is CallControl.State -> Unit
        }
    }

    private fun handleClientMic(client: HostClient, payload: ByteArray) {
        if (payload.size != CALL_FRAME_BYTES) return
        synchronized(lock) {
            if (!stopped && callActive && client.joined && !client.muted) {
                client.uplink.offer(payload)
            }
        }
    }

    private fun endCallIfEmptyLocked() {
        if (!callActive) return
        if (hostJoined) return
        if (clients.values.any { it.joined }) return
        callActive = false
        hostMuted = false
        hostMic.clear()
        clients.values.forEach { client ->
            client.uplink.clear()
        }
    }

    private fun broadcastState() {
        val snapshot: Snapshot
        val recipients: List<HostClient>
        val statePacket: OutboundPacket
        synchronized(lock) {
            if (stopped) return
            val infos = clients.values.map { client ->
                ClientInfo(
                    deviceId = client.deviceId,
                    displayName = client.displayName,
                    joined = client.joined,
                    muted = client.muted
                )
            }
            snapshot = Snapshot(
                callActive = callActive,
                hostJoined = hostJoined,
                hostMuted = hostMuted,
                clients = infos
            )
            val participants = buildList {
                add(
                    CallParticipant(
                        deviceId = localDeviceId,
                        displayName = localName(),
                        isHost = true,
                        inCall = callActive && hostJoined,
                        muted = hostMuted
                    )
                )
                infos.forEach { info ->
                    add(
                        CallParticipant(
                            deviceId = info.deviceId,
                            displayName = info.displayName,
                            isHost = false,
                            inCall = callActive && info.joined,
                            muted = info.muted
                        )
                    )
                }
            }
            val stateBytes = encodeCallControl(
                CallControl.State(
                    callActive = callActive,
                    participants = participants
                )
            )
            statePacket = OutboundPacket(PACKET_CONTROL, stateBytes)
            recipients = clients.values.toList()
        }
        onSnapshot(snapshot)
        recipients.forEach { client ->
            client.controlChannel.trySend(statePacket)
        }
    }

    private fun mixTick() {
        val hostPlayback: ByteArray?
        val clientMixes: List<Pair<HostClient, ByteArray>>
        synchronized(lock) {
            if (stopped || !callActive) return
            val hostFrame = if (hostJoined && !hostMuted) hostMic.poll() else null
            val joinedClients = clients.values.filter { it.joined }
            if (joinedClients.isEmpty()) {
                return
            }
            val framesByClient = joinedClients.map { client ->
                client to client.uplink.poll()
            }
            val activeClientFrames = framesByClient.mapNotNull { (client, frame) ->
                frame?.let { client to it }
            }

            hostPlayback = if (hostJoined) {
                mixPcm16(activeClientFrames.map { it.second })
            } else {
                null
            }

            clientMixes = joinedClients.map { target ->
                val inputs = ArrayList<ByteArray>(joinedClients.size + 1)
                if (hostFrame != null) inputs.add(hostFrame)
                for ((source, frame) in activeClientFrames) {
                    if (source !== target) inputs.add(frame)
                }
                target to mixPcm16(inputs)
            }
        }
        if (hostPlayback != null) {
            onHostMix(hostPlayback)
        }
        clientMixes.forEach { (client, mix) ->
            client.audioChannel.trySend(OutboundPacket(PACKET_MIX, mix))
        }
    }

    private fun closeClient(client: HostClient) {
        client.uplink.clear()
        client.controlChannel.close()
        client.audioChannel.close()
        runCatching { client.socket.close() }
        client.writerJobs.forEach { it.cancel() }
        client.writerJobs = emptyList()
    }

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 5_000
        const val BIND_ATTEMPTS = 3
        const val BIND_RETRY_MS = 250L
    }
}
