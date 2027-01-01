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
import java.net.Socket

/**
 * Client-side call connection to the Wi-Fi Direct host. It stays connected while the P2P
 * link is up, carries call control messages and media frames, and reconnects if the host
 * socket is not ready yet or drops temporarily.
 */
internal class ClientCallConnection(
    private val scope: CoroutineScope,
    private val hostAddress: String,
    private val port: Int,
    private val localDeviceId: String,
    private val localName: () -> String,
    private val onState: (CallControl.State) -> Unit,
    private val onAudio: (ByteArray) -> Unit,
    private val onReady: () -> Unit,
    private val onDisconnected: () -> Unit,
    private val onError: (String) -> Unit
) {
    private data class OutboundPacket(
        val type: Int,
        val payload: ByteArray
    )

    private class Session(
        val socket: Socket,
        val input: DataInputStream,
        val output: DataOutputStream,
        val control: Channel<OutboundPacket>,
        val audio: Channel<OutboundPacket>
    ) {
        @Volatile
        var writerJobs: List<Job> = emptyList()
    }

    private val lock = Any()

    @Volatile
    private var stopped = false

    private var loopJob: Job? = null

    @Volatile
    private var session: Session? = null

    fun start() {
        stopped = false
        loopJob = scope.launch(Dispatchers.IO) { runLoop() }
    }

    fun stop() {
        stopped = true
        loopJob?.cancel()
        loopJob = null
        val current = synchronized(lock) {
            val s = session
            session = null
            s
        }
        current?.let { closeSession(it) }
    }

    fun requestStartAndJoin() {
        sendControl(CallControl.StartCall)
        sendControl(CallControl.SetJoined(joined = true))
    }

    fun setMuted(muted: Boolean) {
        sendControl(CallControl.SetMuted(muted))
    }

    fun leave() {
        sendControl(CallControl.LeaveCall)
    }

    fun sendMic(frame: ByteArray) {
        if (frame.size != CALL_FRAME_BYTES) return
        session?.audio?.trySend(OutboundPacket(PACKET_MIC, frame))
    }

    private fun sendControl(control: CallControl): Boolean {
        val current = session ?: return false
        return current.control.trySend(
            OutboundPacket(PACKET_CONTROL, encodeCallControl(control))
        ).isSuccess
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (currentCoroutineContext().isActive && !stopped) {
            val socket = Socket()
            var currentSession: Session? = null
            var wasReady = false
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(hostAddress, port), CONNECT_TIMEOUT_MS)
                if (stopped) {
                    runCatching { socket.close() }
                    break
                }

                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                val controlChannel = Channel<OutboundPacket>(Channel.UNLIMITED)
                val audioChannel = Channel<OutboundPacket>(
                    capacity = 24,
                    onBufferOverflow = BufferOverflow.DROP_OLDEST
                )
                val newSession = Session(
                    socket = socket,
                    input = input,
                    output = output,
                    control = controlChannel,
                    audio = audioChannel
                )
                currentSession = newSession
                val writeMutex = Mutex()
                val controlWriter = scope.launch(Dispatchers.IO) {
                    writerLoop(newSession, controlChannel, writeMutex)
                }
                val audioWriter = scope.launch(Dispatchers.IO) {
                    writerLoop(newSession, audioChannel, writeMutex)
                }
                newSession.writerJobs = listOf(controlWriter, audioWriter)

                synchronized(lock) {
                    if (!stopped) {
                        session = newSession
                    }
                }
                if (stopped) {
                    closeSession(newSession)
                    break
                }

                controlChannel.trySend(
                    OutboundPacket(
                        PACKET_CONTROL,
                        encodeCallControl(
                            CallControl.Hello(
                                deviceId = localDeviceId,
                                displayName = localName()
                            )
                        )
                    )
                )
                attempt = 0
                wasReady = true
                onReady()

                while (currentCoroutineContext().isActive && !stopped) {
                    val packet = readCallPacket(input) ?: break
                    when (packet.type) {
                        PACKET_CONTROL -> {
                            val control = decodeCallControl(packet.payload)
                            if (control is CallControl.State) {
                                onState(control)
                            }
                        }

                        PACKET_MIX -> {
                            if (packet.payload.size == CALL_FRAME_BYTES) {
                                onAudio(packet.payload)
                            }
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: IOException) {
                // Retry while the Wi-Fi Direct session remains active.
            } catch (error: Throwable) {
                if (wasReady) onError("Voice link error: ${error.message ?: "unknown"}")
            } finally {
                val s = currentSession
                if (s != null) {
                    synchronized(lock) {
                        if (session === s) session = null
                    }
                    closeSession(s)
                } else {
                    runCatching { socket.close() }
                }
            }

            if (wasReady && !stopped && currentCoroutineContext().isActive) {
                onDisconnected()
            }
            if (!currentCoroutineContext().isActive || stopped) break
            attempt++
            val backoffMs = (400L * attempt.coerceAtMost(4)).coerceAtMost(1_600L)
            delay(backoffMs)
        }
    }

    private suspend fun writerLoop(
        session: Session,
        channel: Channel<OutboundPacket>,
        writeMutex: Mutex
    ) {
        try {
            for (packet in channel) {
                writeMutex.withLock {
                    writeCallPacket(session.output, packet.type, packet.payload)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: IOException) {
            runCatching { session.socket.close() }
        }
    }

    private fun closeSession(session: Session) {
        session.control.close()
        session.audio.close()
        runCatching { session.socket.close() }
        session.writerJobs.forEach { it.cancel() }
        session.writerJobs = emptyList()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 3_000
    }
}
