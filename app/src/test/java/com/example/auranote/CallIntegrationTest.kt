package com.example.auranote

import com.example.auranote.call.CALL_FRAME_SAMPLES
import com.example.auranote.call.CallControl
import com.example.auranote.call.ClientCallConnection
import com.example.auranote.call.HostCallServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class CallIntegrationTest {

    @Test
    fun hostAndClientsJoinAndReceivePersonalAudioMixes() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hostSnapshots = MutableStateFlow(
            HostCallServer.Snapshot(
                callActive = false,
                hostJoined = false,
                hostMuted = false,
                clients = emptyList()
            )
        )
        val hostMix = CopyOnWriteArrayList<Int>()
        val aFrames = CopyOnWriteArrayList<Int>()
        val bFrames = CopyOnWriteArrayList<Int>()
        val aStates = MutableStateFlow<CallControl.State?>(null)
        val bStates = MutableStateFlow<CallControl.State?>(null)
        val hostReady = CompletableDeferred<Unit>()
        val aReady = CompletableDeferred<Unit>()
        val bReady = CompletableDeferred<Unit>()
        val aDisconnected = AtomicBoolean(false)
        val bDisconnected = AtomicBoolean(false)

        val host = HostCallServer(
            scope = scope,
            port = port,
            localDeviceId = "host",
            localName = { "Host phone" },
            onSnapshot = { hostSnapshots.value = it },
            onHostMix = { hostMix.add(sampleAtStart(it)) },
            onReady = { hostReady.complete(Unit) },
            onError = { }
        )
        val clientA = ClientCallConnection(
            scope = scope,
            hostAddress = "127.0.0.1",
            port = port,
            localDeviceId = "client-a",
            localName = { "Alice" },
            onState = { aStates.value = it },
            onAudio = { aFrames.add(sampleAtStart(it)) },
            onReady = { aReady.complete(Unit) },
            onDisconnected = { aDisconnected.set(true) },
            onError = { }
        )
        val clientB = ClientCallConnection(
            scope = scope,
            hostAddress = "127.0.0.1",
            port = port,
            localDeviceId = "client-b",
            localName = { "Bob" },
            onState = { bStates.value = it },
            onAudio = { bFrames.add(sampleAtStart(it)) },
            onReady = { bReady.complete(Unit) },
            onDisconnected = { bDisconnected.set(true) },
            onError = { }
        )

        try {
            host.start()
            awaitCondition("host server ready") { hostReady.isCompleted }

            clientA.start()
            clientB.start()
            awaitCondition("clients connected") { aReady.isCompleted && bReady.isCompleted }
            awaitCondition("host sees two clients") {
                hostSnapshots.value.clients.size == 2
            }

            host.startOrJoinFromHost()
            clientA.requestStartAndJoin()
            clientB.requestStartAndJoin()

            awaitCondition("all three joined") {
                val snapshot = hostSnapshots.value
                snapshot.callActive &&
                        snapshot.hostJoined &&
                        snapshot.clients.count { it.joined } == 2
            }
            awaitCondition("client A sees all participants") {
                aStates.value?.participants?.count { it.inCall } == 3
            }
            awaitCondition("client B sees all participants") {
                bStates.value?.participants?.count { it.inCall } == 3
            }

            val hostFrame = pcmFrame(1000)
            val aFrame = pcmFrame(200)
            val bFrame = pcmFrame(300)
            val deadline = System.currentTimeMillis() + 2_500
            while (
                System.currentTimeMillis() < deadline &&
                !(hostMix.contains(500) && aFrames.contains(1300) && bFrames.contains(1200))
            ) {
                host.submitHostMic(hostFrame)
                clientA.sendMic(aFrame)
                clientB.sendMic(bFrame)
                delay(20)
            }

            assertTrue("Host should hear A+B (500), saw $hostMix", hostMix.contains(500))
            assertTrue("Client A should hear host+B (1300), saw $aFrames", aFrames.contains(1300))
            assertTrue("Client B should hear host+A (1200), saw $bFrames", bFrames.contains(1200))
            assertFalse("Client A should not hear its own mic", aFrames.any { it in listOf(200, 500, 1200, 1500) })
            assertFalse("Client B should not hear its own mic", bFrames.any { it in listOf(300, 1300, 1500) })

            host.endCallForAll()
            awaitCondition("clients see call ended") {
                aStates.value?.callActive == false && bStates.value?.callActive == false
            }
            assertTrue(aStates.value!!.participants.none { it.inCall })
            assertTrue(bStates.value!!.participants.none { it.inCall })

            host.stop()
            awaitCondition("clients detect host shutdown") {
                aDisconnected.get() && bDisconnected.get()
            }
        } finally {
            clientA.stop()
            clientB.stop()
            host.stop()
            scope.cancel()
        }
    }

    @Test
    fun clientCanStartCallAndHostCanJoinLater() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hostSnapshots = MutableStateFlow(
            HostCallServer.Snapshot(
                callActive = false,
                hostJoined = false,
                hostMuted = false,
                clients = emptyList()
            )
        )
        val clientStates = MutableStateFlow<CallControl.State?>(null)
        val hostReady = CompletableDeferred<Unit>()
        val clientReady = CompletableDeferred<Unit>()

        val host = HostCallServer(
            scope = scope,
            port = port,
            localDeviceId = "host",
            localName = { "Host phone" },
            onSnapshot = { hostSnapshots.value = it },
            onHostMix = { },
            onReady = { hostReady.complete(Unit) },
            onError = { }
        )
        val client = ClientCallConnection(
            scope = scope,
            hostAddress = "127.0.0.1",
            port = port,
            localDeviceId = "client-a",
            localName = { "Alice" },
            onState = { clientStates.value = it },
            onAudio = { },
            onReady = { clientReady.complete(Unit) },
            onDisconnected = { },
            onError = { }
        )

        try {
            host.start()
            awaitCondition("host ready") { hostReady.isCompleted }
            client.start()
            awaitCondition("client ready") { clientReady.isCompleted }
            awaitCondition("host sees client") { hostSnapshots.value.clients.size == 1 }

            client.requestStartAndJoin()
            awaitCondition("client starts call while host is not joined") {
                val snapshot = hostSnapshots.value
                snapshot.callActive &&
                        !snapshot.hostJoined &&
                        snapshot.clients.singleOrNull()?.joined == true
            }
            awaitCondition("client state shows host available and client in call") {
                val state = clientStates.value ?: return@awaitCondition false
                state.callActive &&
                        state.participants.first { it.isHost }.inCall.not() &&
                        state.participants.first { it.deviceId == "client-a" }.inCall
            }

            host.startOrJoinFromHost()
            awaitCondition("host joins active call") {
                val snapshot = hostSnapshots.value
                snapshot.callActive && snapshot.hostJoined
            }
            awaitCondition("client sees host joined") {
                clientStates.value?.participants?.count { it.inCall } == 2
            }

            client.leave()
            awaitCondition("client leaves but host keeps call active") {
                val snapshot = hostSnapshots.value
                snapshot.callActive &&
                        snapshot.hostJoined &&
                        snapshot.clients.singleOrNull()?.joined == false
            }

            host.leaveHost()
            awaitCondition("call ends when last participant leaves") {
                !hostSnapshots.value.callActive && !hostSnapshots.value.hostJoined
            }
            awaitCondition("client receives ended state") {
                clientStates.value?.callActive == false
            }
        } finally {
            client.stop()
            host.stop()
            scope.cancel()
        }
    }

    private suspend fun awaitCondition(label: String, condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) {
                delay(15)
            }
        }
        assertTrue(label, condition())
    }

    private fun pcmFrame(value: Int): ByteArray {
        val bytes = ByteArray(CALL_FRAME_SAMPLES * 2)
        for (i in 0 until CALL_FRAME_SAMPLES) {
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private fun sampleAtStart(frame: ByteArray): Int {
        val low = frame[0].toInt() and 0xFF
        val high = frame[1].toInt()
        return (high shl 8) or low
    }
}
